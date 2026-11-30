package io.quarkiverse.langchain4j.google.genai.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.model.google.genai.GoogleGenAiTokenUsage;
import io.quarkiverse.langchain4j.cost.CacheTokenUsage;
import io.quarkiverse.langchain4j.cost.CacheTokenUsageResolver;
import io.quarkiverse.langchain4j.runtime.listeners.ReasoningTokenUsage;
import io.quarkiverse.langchain4j.runtime.listeners.ReasoningTokenUsageResolver;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Validates that the Google GenAI extension registers its token usage extractor, so that the core resolvers read
 * the cached and thinking token counts of {@link GoogleGenAiTokenUsage}.
 */
class GoogleGenAiTokenUsageExtractorTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideRuntimeConfigKey("quarkus.langchain4j.google.genai.api-key", "dummy");

    @Inject
    CacheTokenUsageResolver cacheTokenUsageResolver;

    @Inject
    ReasoningTokenUsageResolver reasoningTokenUsageResolver;

    @Test
    void resolvesCachedAndThinkingTokens() {
        GoogleGenAiTokenUsage usage = GoogleGenAiTokenUsage.builder()
                .inputTokenCount(100)
                .outputTokenCount(50)
                .cachedContentTokenCount(7)
                .thoughtsTokenCount(40)
                .build();

        CacheTokenUsage cacheTokenUsage = cacheTokenUsageResolver.resolve(usage);
        assertThat(cacheTokenUsage.cacheReadInputTokens()).isEqualTo(7);
        assertThat(cacheTokenUsage.cacheCreationInputTokens()).isNull();

        ReasoningTokenUsage reasoningTokenUsage = reasoningTokenUsageResolver.resolve(usage);
        assertThat(reasoningTokenUsage.reasoningOutputTokens()).isEqualTo(40);
        assertThat(reasoningTokenUsage.totalOutputTokens(usage.outputTokenCount())).isEqualTo(90);
    }
}
