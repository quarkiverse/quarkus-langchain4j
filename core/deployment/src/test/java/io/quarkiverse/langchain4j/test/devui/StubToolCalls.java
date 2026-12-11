package io.quarkiverse.langchain4j.test.devui;

import java.util.List;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;

/**
 * Helpers of the stub chat models: the tool to call is passed as the text of the first user message.
 */
public class StubToolCalls {

    public static String requestedToolName(List<ChatMessage> messages) {
        return ((UserMessage) messages.get(0)).singleText();
    }

    public static AiMessage toolCall(String toolName) {
        return new AiMessage("", List.of(ToolExecutionRequest.builder()
                .id("tool-" + toolName)
                .name(toolName)
                .arguments("{}")
                .build()));
    }
}
