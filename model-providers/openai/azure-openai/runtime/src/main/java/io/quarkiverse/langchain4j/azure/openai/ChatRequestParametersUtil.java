package io.quarkiverse.langchain4j.azure.openai;

import static dev.langchain4j.model.openai.internal.chat.ResponseFormatType.JSON_OBJECT;
import static dev.langchain4j.model.openai.internal.chat.ResponseFormatType.JSON_SCHEMA;

import dev.langchain4j.internal.JsonSchemaElementUtils;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonRawSchema;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import dev.langchain4j.model.openai.internal.chat.JsonSchema;
import dev.langchain4j.model.openai.internal.chat.ResponseFormat;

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

    /**
     * Get the parallel-tool-calls setting to send to the model.
     *
     * @param params the request parameters
     * @return the request's {@code parallelToolCalls}, or {@code null} when the request has none
     */
    static Boolean getParallelToolCalls(final ChatRequestParameters params) {
        if (params instanceof OpenAiChatRequestParameters oaiParams) {
            return oaiParams.parallelToolCalls();
        }
        return null;
    }

    /**
     * Get the response format to send to the model.
     * <p>
     * Mirrors what langchain4j's own OpenAI models do with the request's
     * {@link dev.langchain4j.model.chat.request.ResponseFormat}: a JSON schema becomes a
     * {@code json_schema} response format, a schema-less JSON format becomes {@code json_object} and an explicit
     * {@code TEXT} format sends none at all.
     *
     * @param params the request parameters
     * @param defaultResponseFormat the configured response format
     * @return the request's response format, or the configured one when the request has none
     */
    static ResponseFormat getResponseFormat(final ChatRequestParameters params, final ResponseFormat defaultResponseFormat) {
        // the request carries langchain4j's ResponseFormat/JsonSchema, the result is the OpenAI API's; both pairs share
        // their simple names, so the request-side ones are only ever held in local variables
        var responseFormat = params.responseFormat();
        if (responseFormat == null) {
            return defaultResponseFormat;
        }
        if (responseFormat.type() == ResponseFormatType.TEXT) {
            return null;
        }
        var jsonSchema = responseFormat.jsonSchema();
        if (jsonSchema == null) {
            return ResponseFormat.builder()
                    .type(JSON_OBJECT)
                    .build();
        }
        if (!(jsonSchema.rootElement() instanceof JsonObjectSchema
                || jsonSchema.rootElement() instanceof JsonRawSchema)) {
            throw new IllegalArgumentException(
                    "For Azure OpenAI, the root element of the JSON Schema must be either a JsonObjectSchema or a JsonRawSchema, but it was: "
                            + jsonSchema.rootElement().getClass());
        }
        // the Azure OpenAI configuration has no strict-schema option, so the schema is sent the way the OpenAI models
        // send it by default (non-strict)
        return ResponseFormat.builder()
                .type(JSON_SCHEMA)
                .jsonSchema(JsonSchema.builder()
                        .name(jsonSchema.name())
                        .strict(false)
                        .schema(JsonSchemaElementUtils.toMap(jsonSchema.rootElement(), false))
                        .build())
                .build();
    }
}
