package io.quarkiverse.langchain4j.openai.common.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.langchain4j.model.openai.OpenAiTokenUsage;
import dev.langchain4j.model.output.TokenUsage;

class OpenAiReasoningTokenUsageExtractorTest {

    private final OpenAiReasoningTokenUsageExtractor extractor = new OpenAiReasoningTokenUsageExtractor();

    @Test
    void mapsReasoningTokensAndIgnoresPlainTokenUsage() {
        assertFalse(extractor.supports(new TokenUsage(10, 20)));

        OpenAiTokenUsage usage = OpenAiTokenUsage.builder()
                .inputTokenCount(100)
                .outputTokenCount(50)
                .outputTokensDetails(OpenAiTokenUsage.OutputTokensDetails.builder().reasoningTokens(30).build())
                .build();

        assertTrue(extractor.supports(usage));
        assertEquals(Integer.valueOf(30), extractor.reasoningOutputTokens(usage));
        assertTrue(extractor.outputTokenCountIncludesReasoning());
    }

    @Test
    void handlesMissingOutputTokensDetails() {
        OpenAiTokenUsage usage = OpenAiTokenUsage.builder()
                .inputTokenCount(100)
                .outputTokenCount(50)
                .build();

        assertNull(extractor.reasoningOutputTokens(usage));
    }
}
