package io.quarkiverse.langchain4j.openai.common.runtime;

import jakarta.inject.Singleton;

import dev.langchain4j.model.openai.OpenAiTokenUsage;
import dev.langchain4j.model.output.TokenUsage;
import io.quarkiverse.langchain4j.runtime.listeners.ReasoningTokenUsageExtractor;

/**
 * Exposes OpenAI reasoning token counts ({@link OpenAiTokenUsage.OutputTokensDetails#reasoningTokens()}) to the
 * provider-neutral tracing machinery in core. OpenAI already counts the reasoning tokens in the completion tokens.
 */
@Singleton
public class OpenAiReasoningTokenUsageExtractor implements ReasoningTokenUsageExtractor<OpenAiTokenUsage> {

    @Override
    public boolean supports(TokenUsage tokenUsage) {
        return tokenUsage instanceof OpenAiTokenUsage;
    }

    @Override
    public Integer reasoningOutputTokens(OpenAiTokenUsage tokenUsage) {
        OpenAiTokenUsage.OutputTokensDetails outputTokensDetails = tokenUsage.outputTokensDetails();
        return outputTokensDetails != null ? outputTokensDetails.reasoningTokens() : null;
    }
}
