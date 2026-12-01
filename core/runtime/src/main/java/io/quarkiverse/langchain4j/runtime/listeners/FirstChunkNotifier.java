package io.quarkiverse.langchain4j.runtime.listeners;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import org.jboss.logging.Logger;

import dev.langchain4j.model.chat.ChatRequestOptions;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteToolCall;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.PartialThinking;
import dev.langchain4j.model.chat.response.PartialThinkingContext;
import dev.langchain4j.model.chat.response.PartialToolCall;
import dev.langchain4j.model.chat.response.PartialToolCallContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import io.smallrye.common.annotation.Experimental;

/**
 * Tells {@link ChatModelListener}s when the first chunk of a streamed model response arrives, which
 * {@link ChatModelListener} has no callback for.
 * <p>
 * A streamed call made through {@link #chat(StreamingChatModel, ChatRequest, StreamingChatResponseHandler)} is observed:
 * a listener that calls {@link #onFirstChunk(Runnable)} from its {@link ChatModelListener#onRequest onRequest} gets its
 * callback run once, when the model first delivers non-empty output. That is text, reasoning, or a tool call, partial or
 * complete, as the GenAI semantic conventions define a chunk. A response delivered without partial output has no first
 * chunk. The callback runs on the thread delivering the chunk,
 * before the chunk is passed on to the handler.
 * <p>
 * The callback is registered on the thread making the call, so it is only run for models that notify their listeners of
 * the request on that thread, as LangChain4j's {@link StreamingChatModel#chat(ChatRequest, StreamingChatResponseHandler)}
 * does. It is never run for blocking calls, nor for streamed calls made directly on the model.
 */
@Experimental("This feature is experimental and the API is subject to change")
public final class FirstChunkNotifier {

    private static final Logger log = Logger.getLogger(FirstChunkNotifier.class);

    private static final ThreadLocal<FirstChunkNotifier> CURRENT = new ThreadLocal<>();

    private final List<Runnable> callbacks = new CopyOnWriteArrayList<>();
    private final AtomicBoolean notified = new AtomicBoolean();

    private FirstChunkNotifier() {
    }

    /**
     * Makes a streamed call on the model, running the callbacks registered by its listeners when the first chunk
     * arrives.
     */
    public static void chat(StreamingChatModel model, ChatRequest request, StreamingChatResponseHandler handler) {
        chat(model, request, null, handler);
    }

    /**
     * Makes a streamed call on the model with the given options, running the callbacks registered by its listeners when
     * the first chunk arrives.
     */
    public static void chat(StreamingChatModel model, ChatRequest request, ChatRequestOptions options,
            StreamingChatResponseHandler handler) {
        FirstChunkNotifier notifier = new FirstChunkNotifier();
        FirstChunkNotifier previous = CURRENT.get();
        CURRENT.set(notifier);
        try {
            StreamingChatResponseHandler observingHandler = notifier.new ObservingHandler(handler);
            if (options == null) {
                model.chat(request, observingHandler);
            } else {
                model.chat(request, options, observingHandler);
            }
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    /**
     * Registers a callback to run when the first chunk of the streamed call being made on this thread arrives. Meant
     * to be called from {@link ChatModelListener#onRequest onRequest}. Does nothing when the call is not observed.
     */
    public static void onFirstChunk(Runnable callback) {
        if (isObserving()) {
            CURRENT.get().callbacks.add(callback);
        }
    }

    /**
     * Whether a callback registered now by {@link #onFirstChunk(Runnable)} may run, that is whether a streamed call is
     * being made on this thread and its first chunk has not arrived yet. Lets a listener skip preparing a callback.
     */
    public static boolean isObserving() {
        FirstChunkNotifier notifier = CURRENT.get();
        return notifier != null && !notifier.notified.get();
    }

    private void chunk() {
        if (!notified.compareAndSet(false, true)) {
            return;
        }
        for (Runnable callback : callbacks) {
            try {
                callback.run();
            } catch (Exception e) {
                log.warn("Failure in a first chunk callback", e);
            }
        }
    }

    private static boolean isEmpty(String text) {
        return text == null || text.isEmpty();
    }

    private class ObservingHandler implements StreamingChatResponseHandler {

        private final StreamingChatResponseHandler delegate;

        private ObservingHandler(StreamingChatResponseHandler delegate) {
            this.delegate = delegate;
        }

        @Override
        public void onPartialResponse(String partialResponse) {
            if (!isEmpty(partialResponse)) {
                chunk();
            }
            delegate.onPartialResponse(partialResponse);
        }

        @Override
        public void onPartialResponse(PartialResponse partialResponse, PartialResponseContext context) {
            if (!isEmpty(partialResponse.text())) {
                chunk();
            }
            delegate.onPartialResponse(partialResponse, context);
        }

        @Override
        public void onPartialThinking(PartialThinking partialThinking) {
            if (!isEmpty(partialThinking.text())) {
                chunk();
            }
            delegate.onPartialThinking(partialThinking);
        }

        @Override
        public void onPartialThinking(PartialThinking partialThinking, PartialThinkingContext context) {
            if (!isEmpty(partialThinking.text())) {
                chunk();
            }
            delegate.onPartialThinking(partialThinking, context);
        }

        @Override
        public void onPartialToolCall(PartialToolCall partialToolCall) {
            // a tool call always carries the tool name
            chunk();
            delegate.onPartialToolCall(partialToolCall);
        }

        @Override
        public void onPartialToolCall(PartialToolCall partialToolCall, PartialToolCallContext context) {
            // a tool call always carries the tool name
            chunk();
            delegate.onPartialToolCall(partialToolCall, context);
        }

        @Override
        public void onCompleteToolCall(CompleteToolCall completeToolCall) {
            // a tool call always carries the tool name
            chunk();
            delegate.onCompleteToolCall(completeToolCall);
        }

        @Override
        public void onUnmappedRawEvent(Object rawEvent) {
            delegate.onUnmappedRawEvent(rawEvent);
        }

        @Override
        public void onCompleteResponse(ChatResponse completeResponse) {
            delegate.onCompleteResponse(completeResponse);
        }

        @Override
        public void onError(Throwable error) {
            delegate.onError(error);
        }
    }
}
