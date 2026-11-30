package io.quarkiverse.langchain4j.runtime.aiservice;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;

class DefaultCommittableChatMemoryTest {

    private static final SystemMessage FIRST = SystemMessage.from("first");
    private static final SystemMessage SECOND = SystemMessage.from("second");
    private static final UserMessage USER = UserMessage.from("hello");

    @Test
    void sameSystemMessageAsTheFirstOneIsNotAddedAgain() {
        DefaultCommittableChatMemory memory = new DefaultCommittableChatMemory(storeWith(FIRST, USER, SECOND));

        memory.add(FIRST);

        assertEquals(List.of(FIRST, USER, SECOND), memory.messages());
    }

    @Test
    void differentSystemMessageReplacesTheFirstOne() {
        DefaultCommittableChatMemory memory = new DefaultCommittableChatMemory(storeWith(FIRST, USER, SECOND));

        memory.add(SystemMessage.from("new"));

        assertEquals(List.of(SystemMessage.from("new"), USER, SECOND), memory.messages());
    }

    private static ChatMemory storeWith(ChatMessage... messages) {
        return new ChatMemory() {
            @Override
            public Object id() {
                return "id";
            }

            @Override
            public void add(ChatMessage message) {
                throw new UnsupportedOperationException();
            }

            @Override
            public List<ChatMessage> messages() {
                return List.of(messages);
            }

            @Override
            public void clear() {
            }
        };
    }
}
