package io.quarkiverse.langchain4j.azure.openai;

import static dev.langchain4j.model.chat.request.ResponseFormatType.TEXT;
import static dev.langchain4j.model.openai.internal.chat.ResponseFormatType.JSON_OBJECT;
import static dev.langchain4j.model.openai.internal.chat.ResponseFormatType.JSON_SCHEMA;

import java.util.Locale;
import java.util.Set;

import dev.langchain4j.internal.JsonSchemaElementUtils;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonRawSchema;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import dev.langchain4j.model.openai.internal.chat.JsonSchema;
import dev.langchain4j.model.openai.internal.chat.ResponseFormat;
import dev.langchain4j.model.openai.internal.chat.ResponseFormatType;

/**
 * An utility class for common operations.
 */
final class ChatRequestParametersUtil {

    private static final String JSON_SCHEMA_RESPONSE_FORMAT = "json_schema";

    private ChatRequestParametersUtil() {
        // Utility class.
    }

    /**
     * Turn the configured {@code response-format} into the response format sent when the request carries none.
     * <p>
     * A configured {@code json_schema} yields {@code null}: there is no schema to send at that point, and a
     * {@code response_format} of type {@code json_schema} without one is rejected by the API. The schema arrives with
     * each request instead (see {@link #toSupportedCapabilities(String)}), the way it does for langchain4j's own OpenAI
     * models.
     *
     * @param configuredResponseFormat the configured response format, may be {@code null}
     * @return the default response format, or {@code null} when none should be sent
     */
    static ResponseFormat toDefaultResponseFormat(final String configuredResponseFormat) {
        if (configuredResponseFormat == null || JSON_SCHEMA_RESPONSE_FORMAT.equalsIgnoreCase(configuredResponseFormat)) {
            return null;
        }
        return ResponseFormat.builder()
                .type(ResponseFormatType.valueOf(configuredResponseFormat.toUpperCase(Locale.ROOT)))
                .build();
    }

    /**
     * The capabilities the model advertises for the configured {@code response-format}.
     * <p>
     * Like langchain4j's own OpenAI chat model, a configured {@code json_schema} advertises
     * {@link Capability#RESPONSE_FORMAT_JSON_SCHEMA}, which makes AI services put the JSON schema of the return type on
     * the request instead of describing it in the prompt.
     *
     * @param configuredResponseFormat the configured response format, may be {@code null}
     * @return the supported capabilities
     */
    static Set<Capability> toSupportedCapabilities(final String configuredResponseFormat) {
        if (JSON_SCHEMA_RESPONSE_FORMAT.equalsIgnoreCase(configuredResponseFormat)) {
            return Set.of(Capability.RESPONSE_FORMAT_JSON_SCHEMA);
        }
        return Set.of();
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
        if (responseFormat.type() == TEXT) {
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
