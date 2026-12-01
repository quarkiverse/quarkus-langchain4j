package io.quarkiverse.langchain4j.runtime.listeners;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.request.ChatRequest;

final class DefaultChatModelFirstChunkContext implements ChatModelFirstChunkContext {

    private final ChatModelRequestContext requestContext;
    private final Instant firstChunkTime;
    private final Duration timeToFirstChunk;

    DefaultChatModelFirstChunkContext(ChatModelRequestContext requestContext, Instant firstChunkTime,
            Duration timeToFirstChunk) {
        this.requestContext = requestContext;
        this.firstChunkTime = firstChunkTime;
        this.timeToFirstChunk = timeToFirstChunk;
    }

    @Override
    public ChatRequest chatRequest() {
        return requestContext.chatRequest();
    }

    @Override
    public ModelProvider modelProvider() {
        return requestContext.modelProvider();
    }

    @Override
    public Map<Object, Object> attributes() {
        return requestContext.attributes();
    }

    @Override
    public Instant firstChunkTime() {
        return firstChunkTime;
    }

    @Override
    public Duration timeToFirstChunk() {
        return timeToFirstChunk;
    }
}
