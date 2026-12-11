package io.quarkiverse.langchain4j.test.toolapproval;

import java.util.function.Supplier;

import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;

/**
 * Streams what {@link ToolCallingChatModel} answers.
 */
public class ToolCallingStreamingChatModel implements StreamingChatModel {

    private final ToolCallingChatModel delegate = new ToolCallingChatModel();

    @Override
    public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
        ChatResponse response = delegate.doChat(chatRequest);
        if (response.aiMessage().text() != null) {
            handler.onPartialResponse(response.aiMessage().text());
        }
        handler.onCompleteResponse(response);
    }

    public static class ModelSupplier implements Supplier<StreamingChatModel> {

        @Override
        public StreamingChatModel get() {
            return new ToolCallingStreamingChatModel();
        }
    }
}
