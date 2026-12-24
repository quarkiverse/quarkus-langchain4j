package io.quarkiverse.langchain4j.runtime.aiservice;

import java.util.ArrayList;
import java.util.List;
import java.util.ListIterator;
import java.util.Optional;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.memory.ChatMemory;
import io.quarkiverse.langchain4j.memory.HistoryViewChatMemory;

/**
 * <pre>
 * A CommittableChatMemory that persists every change to the real ChatMemory
 * immediately, so the ChatMemoryStore always reflects the latest state.
 *
 * This is used when ChatMemoryFlushStrategy.IMMEDIATE is configured.
 * There is no buffering - commit() is a no-op because writing messages
 * to the store already happened on each add().
 * </pre>
 */
class ImmediateFlushChatMemory implements CommittableChatMemory {

    private final ChatMemory delegate;

    ImmediateFlushChatMemory(ChatMemory delegate) {
        this.delegate = delegate;
    }

    @Override
    public Object id() {
        return delegate.id();
    }

    @Override
    public void add(ChatMessage message) {
        if (message instanceof SystemMessage) {
            List<ChatMessage> messages = history();
            Optional<SystemMessage> systemMessage = SystemMessage.findFirst(messages);
            if (systemMessage.isPresent()) {
                if (systemMessage.get().equals(message)) {
                    return; // do not add the same system message
                } else {
                    messages.remove(systemMessage.get()); // need to replace existing system message
                }
            }
            messages.add(0, message); // the system message must be in the first position
            write(messages);
        } else {
            delegate.add(message);
        }
    }

    @Override
    public List<ChatMessage> messages() {
        return delegate.messages();
    }

    @Override
    public void clear() {
        delegate.clear();
    }

    @Override
    public void replaceLastAiMessage(AiMessage newAiMessage) {
        List<ChatMessage> messages = history();
        ListIterator<ChatMessage> it = messages.listIterator(messages.size());
        while (it.hasPrevious()) {
            if (it.previous() instanceof AiMessage) {
                it.set(newAiMessage);
                write(messages);
                return;
            }
        }
    }

    /**
     * Removes the last message if it is an answer of the model, which is an {@link AiMessage} without tool calls.
     */
    void removeLastAnswer() {
        List<ChatMessage> messages = history();
        if (!messages.isEmpty() && messages.get(messages.size() - 1) instanceof AiMessage aiMessage
                && !aiMessage.hasToolExecutionRequests()) {
            messages.remove(messages.size() - 1);
            write(messages);
        }
    }

    /**
     * @return a mutable copy of the stored messages: the full history when the delegate sends a view of it to the model
     */
    private List<ChatMessage> history() {
        return delegate instanceof HistoryViewChatMemory h ? h.history() : new ArrayList<>(delegate.messages());
    }

    private void write(List<ChatMessage> messages) {
        if (delegate instanceof HistoryViewChatMemory h) {
            h.setHistory(messages);
        } else {
            delegate.set(messages);
        }
    }

    @Override
    public void commit() {
        // no-op - messages are already persisted on add()
    }
}
