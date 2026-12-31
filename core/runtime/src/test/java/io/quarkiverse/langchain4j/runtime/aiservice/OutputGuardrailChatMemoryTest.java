package io.quarkiverse.langchain4j.runtime.aiservice;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;

/**
 * What a guardrail does to the chat memory itself is applied, whatever its result is.
 */
class OutputGuardrailChatMemoryTest {

    private final ChatMemory stored = MessageWindowChatMemory.withMaxMessages(10);
    private final CommittableChatMemory chatMemory = new ImmediateFlushChatMemory(stored);

    OutputGuardrailChatMemoryTest() {
        stored.add(UserMessage.from("question"), AiMessage.from("rejected"));
    }

    @Test
    void messagesThatAGuardrailAddsAfterClearingTheMemoryAreKept() {
        OutputGuardrailChatMemory memory = new OutputGuardrailChatMemory(chatMemory);

        memory.clear();
        memory.add(UserMessage.from("start over"));
        assertEquals(List.of(UserMessage.from("start over")), memory.messages());
        memory.complete(false);

        assertEquals(List.of(UserMessage.from("start over")), stored.messages());
    }

    @Test
    void theMemoryStaysClearedWhenTheRejectedAnswerIsRemovedToo() {
        OutputGuardrailChatMemory memory = new OutputGuardrailChatMemory(chatMemory);

        memory.clear();
        // the removal of LangChain4j, which finds no message to add back
        memory.clear();
        memory.complete(true);

        assertEquals(List.of(), stored.messages());
    }
}
