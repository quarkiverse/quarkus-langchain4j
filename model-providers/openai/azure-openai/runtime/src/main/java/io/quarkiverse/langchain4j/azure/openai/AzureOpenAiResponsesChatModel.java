package io.quarkiverse.langchain4j.azure.openai;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;

/**
 * The chat model of the Responses mode. It delegates to langchain4j's OpenAI Responses model, which reports
 * {@link ModelProvider#OPEN_AI}, and reports {@link ModelProvider#AZURE_OPEN_AI} instead, so that listeners, traces and
 * metrics attribute the calls to Azure OpenAI as in the Chat Completions mode.
 */
public class AzureOpenAiResponsesChatModel implements ChatModel {

    private final ChatModel delegate;

    public AzureOpenAiResponsesChatModel(ChatModel delegate) {
        this.delegate = delegate;
    }

    @Override
    public ChatResponse doChat(ChatRequest chatRequest) {
        return delegate.doChat(chatRequest);
    }

    @Override
    public CompletableFuture<ChatResponse> doChatAsync(ChatRequest chatRequest) {
        return delegate.doChatAsync(chatRequest);
    }

    @Override
    public ChatRequestParameters defaultRequestParameters() {
        return delegate.defaultRequestParameters();
    }

    @Override
    public List<ChatModelListener> listeners() {
        return delegate.listeners();
    }

    @Override
    public Set<Capability> supportedCapabilities() {
        return delegate.supportedCapabilities();
    }

    @Override
    public ModelProvider provider() {
        return ModelProvider.AZURE_OPEN_AI;
    }
}
