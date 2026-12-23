package io.quarkiverse.langchain4j.test.devui;

import java.util.List;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;

/**
 * Helpers of the stub chat models: the tool to call, and optionally its JSON arguments, are passed as the text of the
 * first user message, as {@code toolName} or {@code toolName arguments}.
 */
public class StubToolCalls {

    public static String requestedToolName(List<ChatMessage> messages) {
        return requestedText(messages).split(" ", 2)[0];
    }

    public static String requestedArguments(List<ChatMessage> messages) {
        String[] parts = requestedText(messages).split(" ", 2);
        return parts.length == 2 ? parts[1] : "{}";
    }

    public static AiMessage toolCall(String toolName) {
        return toolCall(toolName, "{}");
    }

    public static AiMessage toolCall(String toolName, String arguments) {
        return new AiMessage("", List.of(ToolExecutionRequest.builder()
                .id("tool-" + toolName)
                .name(toolName)
                .arguments(arguments)
                .build()));
    }

    private static String requestedText(List<ChatMessage> messages) {
        return ((UserMessage) messages.get(0)).singleText();
    }
}
