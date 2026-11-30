package io.quarkiverse.langchain4j.runtime.listeners;

import java.util.Collections;
import java.util.List;

import jakarta.inject.Singleton;

import dev.langchain4j.model.output.TokenUsage;
import io.quarkus.arc.All;
import io.smallrye.common.annotation.Experimental;

/**
 * Resolves a provider-neutral {@link ReasoningTokenUsage} from a {@link TokenUsage} by consulting the registered
 * {@link ReasoningTokenUsageExtractor} beans, or {@link ReasoningTokenUsage#none()} when none applies.
 */
@Singleton
@Experimental("This feature is experimental and the API is subject to change")
public class ReasoningTokenUsageResolver {

    private final List<ReasoningTokenUsageExtractor<?>> extractors;

    public ReasoningTokenUsageResolver(@All List<ReasoningTokenUsageExtractor<?>> extractors) {
        this.extractors = extractors != null ? Collections.unmodifiableList(extractors) : Collections.emptyList();
    }

    public ReasoningTokenUsage resolve(TokenUsage tokenUsage) {
        if (tokenUsage != null) {
            for (ReasoningTokenUsageExtractor<?> extractor : extractors) {
                if (extractor.supports(tokenUsage)) {
                    return extract(extractor, tokenUsage);
                }
            }
        }
        return ReasoningTokenUsage.none();
    }

    /**
     * Safe because {@link ReasoningTokenUsageExtractor#supports(TokenUsage)} confirmed that the usage is the
     * extractor's {@code T}.
     */
    @SuppressWarnings("unchecked")
    private static <T extends TokenUsage> ReasoningTokenUsage extract(ReasoningTokenUsageExtractor<T> extractor,
            TokenUsage tokenUsage) {
        return new ReasoningTokenUsage(extractor.reasoningOutputTokens((T) tokenUsage),
                extractor.outputTokenCountIncludesReasoning());
    }
}
