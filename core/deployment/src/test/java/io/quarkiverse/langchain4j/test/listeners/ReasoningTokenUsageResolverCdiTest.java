package io.quarkiverse.langchain4j.test.listeners;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.model.output.TokenUsage;
import io.quarkiverse.langchain4j.runtime.listeners.ReasoningTokenUsage;
import io.quarkiverse.langchain4j.runtime.listeners.ReasoningTokenUsageExtractor;
import io.quarkiverse.langchain4j.runtime.listeners.ReasoningTokenUsageResolver;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Validates that a {@link ReasoningTokenUsageExtractor} contributed as a CDI bean is discovered at build time and
 * injected into {@link ReasoningTokenUsageResolver} through {@code @All}.
 */
class ReasoningTokenUsageResolverCdiTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(TestProviderTokenUsage.class, TestProviderReasoningTokenUsageExtractor.class));

    @Inject
    ReasoningTokenUsageResolver resolver;

    @Test
    void discoversExtractorAndResolvesReasoningTokens() {
        ReasoningTokenUsage result = resolver.resolve(new TestProviderTokenUsage(40));

        assertThat(result.reasoningOutputTokens()).isEqualTo(40);
        assertThat(result.outputTokenCountIncludesReasoning()).isFalse();
        assertThat(result.totalOutputTokens(20)).isEqualTo(60);
    }

    @Test
    void returnsNoneForUnsupportedTokenUsageType() {
        ReasoningTokenUsage result = resolver.resolve(new TokenUsage(10, 20));

        assertThat(result).isEqualTo(ReasoningTokenUsage.none());
        assertThat(result.reasoningOutputTokens()).isNull();
        assertThat(result.totalOutputTokens(20)).isEqualTo(20);
    }

    static final class TestProviderTokenUsage extends TokenUsage {

        private final Integer reasoningTokens;

        TestProviderTokenUsage(Integer reasoningTokens) {
            super(10, 20);
            this.reasoningTokens = reasoningTokens;
        }

        Integer reasoningTokens() {
            return reasoningTokens;
        }
    }

    @Singleton
    static final class TestProviderReasoningTokenUsageExtractor
            implements ReasoningTokenUsageExtractor<TestProviderTokenUsage> {

        @Override
        public boolean supports(TokenUsage tokenUsage) {
            return tokenUsage instanceof TestProviderTokenUsage;
        }

        @Override
        public Integer reasoningOutputTokens(TestProviderTokenUsage tokenUsage) {
            return tokenUsage.reasoningTokens();
        }

        @Override
        public boolean outputTokenCountIncludesReasoning() {
            return false;
        }
    }
}
