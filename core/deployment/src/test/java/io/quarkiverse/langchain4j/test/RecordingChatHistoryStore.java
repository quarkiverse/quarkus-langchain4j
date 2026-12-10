package io.quarkiverse.langchain4j.test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;

import jakarta.enterprise.context.ApplicationScoped;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.invocation.InvocationContext;
import io.quarkiverse.langchain4j.ChatHistoryStore;
import io.quarkiverse.langchain4j.runtime.aiservice.ChatEvent;

/**
 * Test store that keeps every callback as an {@link Entry}, in the order received.
 */
@ApplicationScoped
public class RecordingChatHistoryStore implements ChatHistoryStore {

    private final List<Entry> entries = new CopyOnWriteArrayList<>();
    private volatile CountDownLatch onCancelledLatch;
    private volatile Throwable agentMessageFailure;

    @Override
    public void onUserMessage(InvocationContext context, UserMessage userMessage) {
        String text = userMessage.hasSingleText() ? userMessage.singleText() : userMessage.contents().toString();
        entries.add(new Entry("user", context.chatMemoryId(), text, context));
    }

    @Override
    public void onAgentMessage(InvocationContext context, String agentMessage) {
        Throwable failure = agentMessageFailure;
        if (failure != null) {
            RecordingChatHistoryStore.<RuntimeException> sneakyThrow(failure);
        }
        entries.add(new Entry("agent", context.chatMemoryId(), agentMessage, context));
    }

    @Override
    public void onAgentPartial(InvocationContext context, String chunk) {
        entries.add(new Entry("partial", context.chatMemoryId(), chunk, context));
    }

    @Override
    public void onAgentEvent(InvocationContext context, ChatEvent event) {
        entries.add(new Entry("event", context.chatMemoryId(), event.getClass().getSimpleName(), context));
    }

    @Override
    public void onCompleted(InvocationContext context) {
        entries.add(new Entry("completed", context.chatMemoryId(), null, context));
    }

    @Override
    public void onCancelled(InvocationContext context, String partialAgentMessage) {
        entries.add(new Entry("cancelled", context.chatMemoryId(), partialAgentMessage, context));
        CountDownLatch latch = onCancelledLatch;
        if (latch != null) {
            latch.countDown();
        }
    }

    @Override
    public void onError(InvocationContext context, Throwable error, String partialAgentMessage) {
        entries.add(new Entry("error", context.chatMemoryId(), partialAgentMessage, context));
    }

    /**
     * The recorded entries of the given types, or all of them when no type is given.
     */
    public List<Entry> entries(String... types) {
        if (types.length == 0) {
            return List.copyOf(entries);
        }
        List<String> wanted = List.of(types);
        List<Entry> selected = new ArrayList<>();
        for (Entry entry : entries) {
            if (wanted.contains(entry.type())) {
                selected.add(entry);
            }
        }
        return selected;
    }

    public void clear() {
        entries.clear();
        agentMessageFailure = null;
    }

    /**
     * Makes {@code onAgentMessage} throw the given exception, checked or not, until {@link #clear()}.
     */
    public void failOnAgentMessage(Throwable failure) {
        this.agentMessageFailure = failure;
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void sneakyThrow(Throwable failure) throws E {
        throw (E) failure;
    }

    public void setOnCancelledLatch(CountDownLatch latch) {
        this.onCancelledLatch = latch;
    }

    public record Entry(String type, Object memoryId, String message, InvocationContext context) {
    }
}
