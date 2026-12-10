package io.quarkiverse.langchain4j.runtime.aiservice;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.jboss.logging.Logger;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.chat.response.ChatResponse;
import io.quarkiverse.langchain4j.ChatHistoryStore;
import io.smallrye.mutiny.Multi;

/**
 * Bridges one AI service invocation to a {@link ChatHistoryStore}: calls the store defensively, buffers streamed
 * text and guarantees at most one terminal callback per turn.
 * <p>
 * A store that throws never breaks the conversation: the exception is logged and swallowed.
 */
public final class ChatHistoryRecorder {

    private static final Logger log = Logger.getLogger(ChatHistoryRecorder.class);

    private final ChatHistoryStore store;
    private final InvocationContext context;
    private final StringBuilder buffer = new StringBuilder();
    private final AtomicBoolean userMessageRecorded = new AtomicBoolean();
    private final AtomicBoolean terminated = new AtomicBoolean();

    public ChatHistoryRecorder(ChatHistoryStore store, InvocationContext context) {
        this.store = store;
        this.context = context;
    }

    public void userMessage(UserMessage userMessage) {
        try {
            store.onUserMessage(context, userMessage);
            userMessageRecorded.set(true);
        } catch (Exception e) {
            warn("user message", e);
        }
    }

    public void partial(String chunk) {
        if (chunk == null) {
            return;
        }
        synchronized (buffer) {
            buffer.append(chunk);
        }
        try {
            store.onAgentPartial(context, chunk);
        } catch (Exception e) {
            warn("partial agent message", e);
        }
    }

    /**
     * Records the end of a turn that produced the given final text, which may be {@code null} when no final model
     * response exists, for example when a tool returns immediately.
     */
    public void completed(String agentText) {
        if (!terminated.compareAndSet(false, true)) {
            return;
        }
        if (agentText != null) {
            try {
                store.onAgentMessage(context, agentText);
            } catch (Exception e) {
                warn("agent message", e);
            }
        }
        try {
            store.onCompleted(context);
        } catch (Exception e) {
            warn("completion", e);
        }
    }

    /**
     * Records the end of a streamed turn. The text of the final model response wins over the streamed chunks when
     * it is known, because the chunks also include the text the model streamed before calling tools.
     */
    public void streamCompleted(ChatResponse finalResponse) {
        String text = finalResponse == null || finalResponse.aiMessage() == null ? null
                : finalResponse.aiMessage().text();
        completed(text != null && !text.isEmpty() ? text : nullIfEmpty(bufferedText()));
    }

    public void streamCompleted() {
        completed(nullIfEmpty(bufferedText()));
    }

    /**
     * Records a failure, unless the user message was never recorded or the turn already ended.
     */
    public void failed(Throwable error) {
        if (!userMessageRecorded.get() || !terminated.compareAndSet(false, true)) {
            return;
        }
        try {
            store.onError(context, error, bufferedText());
        } catch (Exception e) {
            warn("failure", e);
        }
    }

    public void cancelled() {
        if (!userMessageRecorded.get() || !terminated.compareAndSet(false, true)) {
            return;
        }
        try {
            store.onCancelled(context, bufferedText());
        } catch (Exception e) {
            warn("cancellation", e);
        }
    }

    /**
     * Observes one item of a {@code Multi<String>} or {@code Multi<ChatEvent>} response.
     */
    public void streamItem(Object item) {
        if (item instanceof String chunk) {
            partial(chunk);
            return;
        }
        if (item instanceof ChatEvent event) {
            try {
                store.onAgentEvent(context, event);
            } catch (Exception e) {
                warn("agent event", e);
            }
            if (event instanceof ChatEvent.PartialResponseEvent partialResponse) {
                partial(partialResponse.getChunk());
            } else if (event instanceof ChatEvent.AccumulatedResponseEvent accumulated) {
                replaceBuffer(accumulated.getMessage());
            }
        }
    }

    /**
     * Records the lifecycle of the given streaming response without altering what the subscriber receives.
     */
    public Multi<?> attach(Multi<?> stream) {
        return recordFailure(stream
                .onItem().invoke(new Consumer<Object>() {
                    @Override
                    public void accept(Object item) {
                        streamItem(item);
                    }
                })
                .onCompletion().invoke(new Runnable() {
                    @Override
                    public void run() {
                        streamCompleted();
                    }
                })
                .onCancellation().invoke(new Runnable() {
                    @Override
                    public void run() {
                        cancelled();
                    }
                }));
    }

    /**
     * Records a failure of the given stream without altering what the subscriber receives.
     */
    public <T> Multi<T> recordFailure(Multi<T> stream) {
        return stream.onFailure().invoke(new Consumer<Throwable>() {
            @Override
            public void accept(Throwable error) {
                failed(error);
            }
        });
    }

    private void replaceBuffer(String text) {
        synchronized (buffer) {
            buffer.setLength(0);
            if (text != null) {
                buffer.append(text);
            }
        }
    }

    private static String nullIfEmpty(String text) {
        return text.isEmpty() ? null : text;
    }

    private String bufferedText() {
        synchronized (buffer) {
            return buffer.toString();
        }
    }

    private void warn(String operation, Exception e) {
        log.warnf(e, "Failed to record %s for memoryId=%s, continuing without recording.", operation,
                context.chatMemoryId());
    }
}
