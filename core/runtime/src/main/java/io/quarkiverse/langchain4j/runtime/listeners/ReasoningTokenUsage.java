package io.quarkiverse.langchain4j.runtime.listeners;

import dev.langchain4j.model.output.TokenUsage;
import io.smallrye.common.annotation.Experimental;

/**
 * Provider-neutral view of the reasoning (thinking) token count reported for a single chat response.
 *
 * @param reasoningOutputTokens output tokens the model spent on reasoning, or {@code null} if unknown
 * @param outputTokenCountIncludesReasoning whether {@link TokenUsage#outputTokenCount()} already includes the
 *        reasoning tokens
 */
@Experimental("This feature is experimental and the API is subject to change")
public record ReasoningTokenUsage(Integer reasoningOutputTokens, boolean outputTokenCountIncludesReasoning) {

    public static ReasoningTokenUsage none() {
        return new ReasoningTokenUsage(null, true);
    }

    /**
     * Returns the output token count as the OpenTelemetry GenAI semantic conventions define it, that is including the
     * reasoning tokens, or {@code null} if the given output token count is {@code null}.
     */
    public Integer totalOutputTokens(Integer outputTokenCount) {
        if (outputTokenCount == null || outputTokenCountIncludesReasoning || reasoningOutputTokens == null) {
            return outputTokenCount;
        }
        return outputTokenCount + reasoningOutputTokens;
    }
}
