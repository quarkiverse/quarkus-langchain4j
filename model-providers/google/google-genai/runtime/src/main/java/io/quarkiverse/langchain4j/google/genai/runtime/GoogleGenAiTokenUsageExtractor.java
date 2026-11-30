package io.quarkiverse.langchain4j.google.genai.runtime;

import jakarta.inject.Singleton;

import dev.langchain4j.model.google.genai.GoogleGenAiTokenUsage;
import io.quarkiverse.langchain4j.cost.AbstractTypeSupportingCacheTokenUsageExtractor;
import io.quarkiverse.langchain4j.cost.CacheTokenUsage;
import io.quarkiverse.langchain4j.runtime.listeners.ReasoningTokenUsageExtractor;

/**
 * Exposes the cached and thinking token counts of {@link GoogleGenAiTokenUsage} to the provider-neutral metrics and
 * tracing machinery in core.
 * <p>
 * Gemini reports only cached (read) content tokens, so the cache-creation slot is always {@code null}. Its output token
 * count excludes the thinking tokens.
 */
@Singleton
public class GoogleGenAiTokenUsageExtractor
        extends AbstractTypeSupportingCacheTokenUsageExtractor<GoogleGenAiTokenUsage>
        implements ReasoningTokenUsageExtractor<GoogleGenAiTokenUsage> {

    @Override
    public CacheTokenUsage extract(GoogleGenAiTokenUsage tokenUsage) {
        return new CacheTokenUsage(tokenUsage.cachedContentTokenCount(), null);
    }

    @Override
    public Integer reasoningOutputTokens(GoogleGenAiTokenUsage tokenUsage) {
        return tokenUsage.thoughtsTokenCount();
    }

    @Override
    public boolean outputTokenCountIncludesReasoning() {
        return false;
    }
}
