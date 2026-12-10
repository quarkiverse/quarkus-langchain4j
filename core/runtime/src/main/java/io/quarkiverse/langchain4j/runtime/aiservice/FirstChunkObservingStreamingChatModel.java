package io.quarkiverse.langchain4j.runtime.aiservice;

import java.util.List;
import java.util.Set;
import java.util.concurrent.Flow;

import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatRequestOptions;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatModelStreamingEvent;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import io.quarkiverse.langchain4j.runtime.listeners.FirstChunkNotifier;

/**
 * Streaming model used by the {@code TokenStream} AI service methods, which are implemented by the upstream LangChain4j
 * {@code AiServiceTokenStream}, so that their calls are observed by the {@link FirstChunkNotifier}.
 */
class FirstChunkObservingStreamingChatModel implements StreamingChatModel {

    private final StreamingChatModel delegate;

    FirstChunkObservingStreamingChatModel(StreamingChatModel delegate) {
        this.delegate = delegate;
    }

    StreamingChatModel delegate() {
        return delegate;
    }

    @Override
    public void chat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
        FirstChunkNotifier.chat(delegate, chatRequest, handler);
    }

    @Override
    public void chat(ChatRequest chatRequest, ChatRequestOptions options, StreamingChatResponseHandler handler) {
        FirstChunkNotifier.chat(delegate, chatRequest, options, handler);
    }

    @Override
    public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
        delegate.doChat(chatRequest, handler);
    }

    @Override
    public Flow.Publisher<ChatModelStreamingEvent> chat(ChatRequest chatRequest) {
        return delegate.chat(chatRequest);
    }

    @Override
    public Flow.Publisher<ChatModelStreamingEvent> doChat(ChatRequest chatRequest) {
        return delegate.doChat(chatRequest);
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
    public ModelProvider provider() {
        return delegate.provider();
    }

    @Override
    public Set<Capability> supportedCapabilities() {
        return delegate.supportedCapabilities();
    }
}
