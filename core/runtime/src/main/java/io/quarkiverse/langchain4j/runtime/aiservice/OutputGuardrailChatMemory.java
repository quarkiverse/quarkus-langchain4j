package io.quarkiverse.langchain4j.runtime.aiservice;

import java.util.ArrayList;
import java.util.List;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.memory.ChatMemory;

/**
 * The chat memory of an invocation while its output guardrails run.
 * <p>
 * When a guardrail asks for the removal of the answer that it rejected, LangChain4j clears the chat memory and adds the
 * other messages back. A {@link CommittableChatMemory} would lose the conversation that way: it can clear the stored
 * messages at once, but store the ones that are added back only when the invocation succeeds. A guardrail can also clear
 * the memory itself, so nothing is cleared until {@link #complete(boolean)} knows which of the two it was.
 */
final class OutputGuardrailChatMemory implements ChatMemory {

    private final CommittableChatMemory chatMemory;
    private final List<ChatMessage> addedAfterClear = new ArrayList<>();
    private int clears;

    OutputGuardrailChatMemory(CommittableChatMemory chatMemory) {
        this.chatMemory = chatMemory;
    }

    @Override
    public Object id() {
        return chatMemory.id();
    }

    @Override
    public void add(ChatMessage message) {
        if (clears == 0) {
            chatMemory.add(message);
        } else {
            addedAfterClear.add(message);
        }
    }

    @Override
    public List<ChatMessage> messages() {
        return clears == 0 ? chatMemory.messages() : new ArrayList<>(addedAfterClear);
    }

    @Override
    public void clear() {
        clears++;
        addedAfterClear.clear();
    }

    /**
     * Applies what happened to the memory, once the output guardrails are done.
     *
     * @param rejectedAnswerRemoved whether LangChain4j removed the rejected answer, which it does last
     */
    void complete(boolean rejectedAnswerRemoved) {
        if (rejectedAnswerRemoved && clears == 1) {
            chatMemory.removeRejectedAnswer();
        } else if (clears > 0) {
            chatMemory.clear();
            chatMemory.add(addedAfterClear);
        }
    }
}
