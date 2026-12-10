package io.quarkiverse.langchain4j.azure.openai;

import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;

/**
 * An utility class for common operations.
 */
final class ChatRequestParametersUtil {

    private ChatRequestParametersUtil() {
        // Utility class.
    }

    /**
     * Get reasoning effort to send to the model.
     *
     * @param params the request parameters
     * @param defaultEffort the configured reasoning effort
     * @return the request's reasoning effort, or the configured one when the request has none
     */
    static String getReasoningEffort(final ChatRequestParameters params, final String defaultEffort) {

        if (params instanceof OpenAiChatRequestParameters oaiParams && oaiParams.reasoningEffort() != null) {
            return oaiParams.reasoningEffort();
        }

        return defaultEffort;
    }
}
