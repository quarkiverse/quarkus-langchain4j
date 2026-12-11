package io.quarkiverse.langchain4j.test.toolapproval;

import java.util.List;
import java.util.function.Supplier;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;

/**
 * Calls {@code getBalance} and {@code transferMoney} in one response when it gets a user message, and answers with
 * the results of the tools once it has them.
 */
public class ToolCallingChatModel implements ChatModel {

    @Override
    public ChatResponse doChat(ChatRequest chatRequest) {
        List<ChatMessage> messages = chatRequest.messages();
        ChatMessage last = messages.get(messages.size() - 1);
        if (last instanceof ToolExecutionResultMessage) {
            StringBuilder answer = new StringBuilder();
            for (ChatMessage message : messages) {
                if (message instanceof ToolExecutionResultMessage result) {
                    answer.append('[').append(result.toolName()).append(": ").append(result.text()).append(']');
                }
            }
            return ChatResponse.builder().aiMessage(AiMessage.from(answer.toString())).build();
        }
        return ChatResponse.builder()
                .aiMessage(AiMessage.from(
                        ToolExecutionRequest.builder().id("1").name("getBalance").arguments("{}").build(),
                        ToolExecutionRequest.builder().id("2").name("transferMoney")
                                .arguments("{\"recipient\":\"Bob\",\"amount\":50}").build()))
                .build();
    }

    public static class ModelSupplier implements Supplier<ChatModel> {

        @Override
        public ChatModel get() {
            return new ToolCallingChatModel();
        }
    }
}
