package io.quarkiverse.langchain4j.runtime.listeners;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.request.ChatRequest;
import io.smallrye.common.annotation.Experimental;

/**
 * The arrival of the first chunk of a streamed model response, as seen by a {@link ChatModelSpanContributor}.
 */
@Experimental("This feature is experimental and the API is subject to change")
public sealed interface ChatModelFirstChunkContext permits DefaultChatModelFirstChunkContext {

    /**
     * The request of the call.
     */
    ChatRequest chatRequest();

    /**
     * The provider of the model.
     */
    ModelProvider modelProvider();

    /**
     * The attributes shared with the other methods of the listeners and contributors for this call.
     */
    Map<Object, Object> attributes();

    /**
     * When the first chunk arrived.
     */
    Instant firstChunkTime();

    /**
     * The time from the request to the first chunk.
     */
    Duration timeToFirstChunk();
}
