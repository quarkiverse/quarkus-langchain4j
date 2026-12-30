package io.quarkiverse.langchain4j.azure.openai;

import static dev.langchain4j.internal.RetryUtils.withRetry;
import static dev.langchain4j.internal.Utils.getOrDefault;
import static dev.langchain4j.internal.Utils.isNullOrEmpty;
import static dev.langchain4j.internal.ValidationUtils.ensureNotBlank;
import static dev.langchain4j.model.openai.internal.OpenAiUtils.aiMessageFrom;
import static dev.langchain4j.model.openai.internal.OpenAiUtils.finishReasonFrom;
import static dev.langchain4j.model.openai.internal.OpenAiUtils.toFunctions;
import static dev.langchain4j.model.openai.internal.OpenAiUtils.toOpenAiMessages;
import static dev.langchain4j.model.openai.internal.OpenAiUtils.toOpenAiToolChoice;
import static dev.langchain4j.model.openai.internal.OpenAiUtils.toTools;
import static dev.langchain4j.model.openai.internal.OpenAiUtils.tokenUsageFrom;
import static io.quarkiverse.langchain4j.azure.openai.ChatRequestParametersUtil.getParallelToolCalls;
import static io.quarkiverse.langchain4j.azure.openai.ChatRequestParametersUtil.getReasoningEffort;
import static io.quarkiverse.langchain4j.azure.openai.ChatRequestParametersUtil.getResponseFormat;
import static io.quarkiverse.langchain4j.azure.openai.ChatRequestParametersUtil.toDefaultResponseFormat;
import static io.quarkiverse.langchain4j.azure.openai.ChatRequestParametersUtil.toSupportedCapabilities;
import static java.time.Duration.ofSeconds;

import java.net.Proxy;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.ChatResponseMetadata;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import dev.langchain4j.model.openai.internal.OpenAiClient;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionRequest;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionResponse;
import dev.langchain4j.model.openai.internal.chat.ResponseFormat;
import io.quarkiverse.langchain4j.openai.common.QuarkusOpenAiClient;

/**
 * Represents an OpenAI language model, hosted on Azure, that has a chat completion interface, such as gpt-3.5-turbo.
 * <p>
 * Mandatory parameters for initialization are: {@code apiVersion}, {@code apiKey}, and either {@code endpoint} OR
 * {@code resourceName} and {@code deploymentName}.
 * <p>
 * There are two primary authentication methods to access Azure OpenAI:
 * <p>
 * 1. API Key Authentication: For this type of authentication, HTTP requests must include the
 * API Key in the "api-key" HTTP header.
 * <p>
 * 2. Azure Active Directory Authentication: For this type of authentication, HTTP requests must include the
 * authentication/access token in the "Authorization" HTTP header.
 * <p>
 * <a href="https://learn.microsoft.com/en-us/azure/ai-services/openai/reference">More information</a>
 * <p>
 * Please note, that currently, only API Key authentication is supported by this class,
 * second authentication option will be supported later.
 */
public class AzureOpenAiChatModel implements ChatModel {

    /**
     * Minimum Azure API version that supports the 'tools' parameter instead of the deprecated 'functions' parameter.
     */
    private static final String TOOLS_MIN_API_VERSION = "2023-12-01";

    private final OpenAiClient client;
    private final String apiVersion;
    private final String modelName;
    private final Double temperature;
    private final Integer seed;
    private final Double topP;
    private final Integer maxTokens;
    private final Integer maxCompletionTokens;
    private final String reasoningEffort;
    private final Double presencePenalty;
    private final Double frequencyPenalty;
    private final List<String> stop;
    private final Integer maxRetries;
    private final TokenCountEstimator tokenizer;
    private final ResponseFormat responseFormat;
    private final Set<Capability> supportedCapabilities;
    private final List<ChatModelListener> listeners;
    private final ChatRequestParameters defaultRequestParameters;

    public AzureOpenAiChatModel(String endpoint,
            String apiVersion,
            String apiKey,
            String adToken,
            String modelName,
            TokenCountEstimator tokenizer,
            Double temperature,
            Integer seed,
            Double topP,
            Integer maxTokens,
            Integer maxCompletionTokens,
            String reasoningEffort,
            Double presencePenalty,
            Double frequencyPenalty,
            List<String> stop,
            Duration timeout,
            Integer maxRetries,
            Proxy proxy,
            String responseFormat,
            Boolean logRequests,
            Boolean logResponses,
            Boolean logCurl,
            String configName, List<ChatModelListener> listeners) {
        this.listeners = listeners;
        this.apiVersion = apiVersion;
        this.modelName = modelName;

        timeout = getOrDefault(timeout, ofSeconds(60));

        this.client = QuarkusOpenAiClient.builder()
                .baseUrl(ensureNotBlank(endpoint, "endpoint"))
                .apiVersion(apiVersion)
                .callTimeout(timeout)
                .connectTimeout(timeout)
                .readTimeout(timeout)
                .writeTimeout(timeout)
                .proxy(proxy)
                .logRequests(logRequests)
                .logResponses(logResponses)
                .logCurl(logCurl != null && logCurl)
                .userAgent(Consts.DEFAULT_USER_AGENT)
                .azureAdToken(adToken)
                .azureApiKey(apiKey)
                .configName(configName)
                .build();

        this.temperature = temperature;
        this.seed = seed;
        this.topP = topP;
        this.maxTokens = maxTokens;
        this.maxCompletionTokens = maxCompletionTokens;
        this.reasoningEffort = reasoningEffort;
        this.presencePenalty = presencePenalty;
        this.frequencyPenalty = frequencyPenalty;
        this.stop = isNullOrEmpty(stop) ? null : List.copyOf(stop);
        this.maxRetries = getOrDefault(maxRetries, 1);
        if (this.maxRetries < 1) {
            throw new IllegalArgumentException("max-retries must be at least 1");
        }
        this.tokenizer = tokenizer;
        this.responseFormat = toDefaultResponseFormat(responseFormat);
        this.supportedCapabilities = toSupportedCapabilities(responseFormat);
        this.defaultRequestParameters = OpenAiChatRequestParameters.builder()
                .modelName(modelName)
                .seed(seed)
                .maxCompletionTokens(maxCompletionTokens)
                .temperature(temperature)
                .topP(topP)
                .maxOutputTokens(maxTokens)
                .reasoningEffort(reasoningEffort)
                .presencePenalty(presencePenalty)
                .frequencyPenalty(frequencyPenalty)
                .stopSequences(this.stop)
                .build();
    }

    /**
     * Exposes the configured listeners to the langchain4j {@code chat(...)} default methods, which take care of
     * notifying them (with the current invocation id, the per-call listener attributes and any globally
     * registered observability listeners) around {@code doChat(...)}.
     */
    @Override
    public List<ChatModelListener> listeners() {
        return listeners;
    }

    /**
     * The model-level parameters, merged under the per-request ones by the langchain4j {@code chat(...)} default
     * methods before {@code doChat(...)} is called, so listeners see the effective request.
     */
    @Override
    public ChatRequestParameters defaultRequestParameters() {
        return defaultRequestParameters;
    }

    private Integer seed(ChatRequestParameters parameters) {
        return parameters instanceof OpenAiChatRequestParameters openAiParameters
                ? getOrDefault(openAiParameters.seed(), seed)
                : seed;
    }

    private Integer maxCompletionTokens(ChatRequestParameters parameters) {
        return parameters instanceof OpenAiChatRequestParameters openAiParameters
                ? getOrDefault(openAiParameters.maxCompletionTokens(), maxCompletionTokens)
                : maxCompletionTokens;
    }

    @Override
    public Set<Capability> supportedCapabilities() {
        return supportedCapabilities;
    }

    @Override
    public ModelProvider provider() {
        return ModelProvider.AZURE_OPEN_AI;
    }

    @Override
    public ChatResponse doChat(ChatRequest chatRequest) {
        List<ChatMessage> messages = chatRequest.messages();
        List<ToolSpecification> toolSpecifications = chatRequest.toolSpecifications();
        ChatRequestParameters parameters = chatRequest.parameters();

        ChatCompletionRequest.Builder requestBuilder = ChatCompletionRequest.builder()
                .messages(toOpenAiMessages(messages))
                .temperature(getOrDefault(parameters.temperature(), temperature))
                .seed(seed(parameters))
                .topP(getOrDefault(parameters.topP(), topP))
                .maxTokens(getOrDefault(parameters.maxOutputTokens(), maxTokens))
                .maxCompletionTokens(maxCompletionTokens(parameters))
                .reasoningEffort(getReasoningEffort(parameters, reasoningEffort))
                .presencePenalty(getOrDefault(parameters.presencePenalty(), presencePenalty))
                .frequencyPenalty(getOrDefault(parameters.frequencyPenalty(), frequencyPenalty))
                .stop(isNullOrEmpty(parameters.stopSequences()) ? stop : parameters.stopSequences())
                .responseFormat(getResponseFormat(parameters, responseFormat));

        if (usesV1Endpoint()) {
            // v1 endpoints have no deployment in the URL, so the deployment is selected through the model
            requestBuilder.model(modelName);
        }

        if (toolSpecifications != null && !toolSpecifications.isEmpty()) {
            if (supportsTools()) {
                requestBuilder.tools(toTools(toolSpecifications, false))
                        .toolChoice(toOpenAiToolChoice(parameters.toolChoice()))
                        .parallelToolCalls(getParallelToolCalls(parameters));
            } else {
                requestBuilder.functions(toFunctions(toolSpecifications));
            }
        }

        ChatCompletionRequest request = requestBuilder.build();

        ChatCompletionResponse chatCompletionResponse = withRetry(() -> client.chatCompletion(request).execute(),
                maxRetries);

        // the id and model name reported by Azure used to reach the listeners through a hand-built listener
        // response; now they travel on the response itself
        return ChatResponse.builder()
                .aiMessage(aiMessageFrom(chatCompletionResponse))
                .metadata(ChatResponseMetadata.builder()
                        .id(chatCompletionResponse.id())
                        .modelName(chatCompletionResponse.model())
                        .tokenUsage(tokenUsageFrom(chatCompletionResponse.usage()))
                        .finishReason(finishReasonFrom(chatCompletionResponse.choices().get(0).finishReason()))
                        .build())
                .build();
    }

    /**
     * Returns {@code true} if the configured Azure API version supports the {@code tools} parameter.
     * The {@code tools} parameter was introduced in Azure API version {@code 2023-12-01-preview}.
     * Older API versions only support the deprecated {@code functions} parameter.
     * The unversioned v1 endpoints always support {@code tools}.
     */
    private boolean supportsTools() {
        if (usesV1Endpoint()) {
            return true;
        }
        // Strip any suffix like "-preview" for comparison, e.g. "2023-12-01-preview" -> "2023-12-01"
        String normalized = apiVersion.length() > 10 ? apiVersion.substring(0, 10) : apiVersion;
        return normalized.compareTo(TOOLS_MIN_API_VERSION) >= 0;
    }

    /**
     * The v1 endpoints are not versioned, so a model built without an API version targets them.
     */
    private boolean usesV1Endpoint() {
        return apiVersion == null;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static class Builder {

        private String endpoint;
        private String apiVersion;
        private String apiKey;
        private String adToken;
        private String modelName;
        private TokenCountEstimator tokenizer;
        private Double temperature;
        private Integer seed;
        private Double topP;
        private Integer maxTokens;
        private Integer maxCompletionTokens;
        private String reasoningEffort;
        private Double presencePenalty;
        private Double frequencyPenalty;
        private List<String> stop;
        private Duration timeout;
        private Integer maxRetries;
        private Proxy proxy;
        private String responseFormat;
        private Boolean logRequests;
        private Boolean logResponses;
        private Boolean logCurl;
        private String configName;
        private List<ChatModelListener> listeners = Collections.emptyList();

        /**
         * Sets the Azure OpenAI endpoint. This is a mandatory parameter.
         *
         * @param endpoint The Azure OpenAI endpoint in the format:
         *        https://{resource-name}.openai.azure.com/openai/deployments/{deployment-name}
         * @return builder
         */
        public Builder endpoint(String endpoint) {
            this.endpoint = endpoint;
            return this;
        }

        /**
         * Sets the Azure OpenAI API version. This is a mandatory parameter.
         *
         * @param apiVersion The Azure OpenAI api version in the format: 2023-05-15
         * @return builder
         */
        public Builder apiVersion(String apiVersion) {
            this.apiVersion = apiVersion;
            return this;
        }

        public Builder configName(String configName) {
            this.configName = configName;
            return this;
        }

        /**
         * Sets the Azure OpenAI API key. This is a mandatory parameter.
         *
         * @param apiKey The Azure OpenAI API key.
         * @return builder
         */
        public Builder apiKey(String apiKey) {
            this.apiKey = apiKey;
            return this;
        }

        public Builder adToken(String adToken) {
            this.adToken = adToken;
            return this;
        }

        public Builder modelName(String modelName) {
            this.modelName = modelName;
            return this;
        }

        public Builder tokenizer(TokenCountEstimator tokenizer) {
            this.tokenizer = tokenizer;
            return this;
        }

        public Builder temperature(Double temperature) {
            this.temperature = temperature;
            return this;
        }

        public Builder seed(Integer seed) {
            this.seed = seed;
            return this;
        }

        public Builder topP(Double topP) {
            this.topP = topP;
            return this;
        }

        public Builder maxTokens(Integer maxTokens) {
            this.maxTokens = maxTokens;
            return this;
        }

        /**
         * Sets {@code max_completion_tokens}, the upper bound for the generated tokens, including reasoning tokens.
         * Reasoning models reject {@code max_tokens} and need this one instead.
         */
        public Builder maxCompletionTokens(Integer maxCompletionTokens) {
            this.maxCompletionTokens = maxCompletionTokens;
            return this;
        }

        public Builder reasoningEffort(String reasoningEffort) {
            this.reasoningEffort = reasoningEffort;
            return this;
        }

        public Builder presencePenalty(Double presencePenalty) {
            this.presencePenalty = presencePenalty;
            return this;
        }

        public Builder frequencyPenalty(Double frequencyPenalty) {
            this.frequencyPenalty = frequencyPenalty;
            return this;
        }

        public Builder stop(List<String> stop) {
            this.stop = stop;
            return this;
        }

        public Builder timeout(Duration timeout) {
            this.timeout = timeout;
            return this;
        }

        public Builder maxRetries(Integer maxRetries) {
            this.maxRetries = maxRetries;
            return this;
        }

        public Builder proxy(Proxy proxy) {
            this.proxy = proxy;
            return this;
        }

        public Builder responseFormat(String responseFormat) {
            this.responseFormat = responseFormat;
            return this;
        }

        public Builder logRequests(Boolean logRequests) {
            this.logRequests = logRequests;
            return this;
        }

        public Builder logResponses(Boolean logResponses) {
            this.logResponses = logResponses;
            return this;
        }

        public Builder logCurl(Boolean logCurl) {
            this.logCurl = logCurl;
            return this;
        }

        public Builder listeners(List<ChatModelListener> listeners) {
            this.listeners = listeners;
            return this;
        }

        public AzureOpenAiChatModel build() {
            return new AzureOpenAiChatModel(endpoint,
                    apiVersion,
                    apiKey,
                    adToken,
                    modelName,
                    tokenizer,
                    temperature,
                    seed,
                    topP,
                    maxTokens,
                    maxCompletionTokens,
                    reasoningEffort,
                    presencePenalty,
                    frequencyPenalty,
                    stop,
                    timeout,
                    maxRetries,
                    proxy,
                    responseFormat,
                    logRequests,
                    logResponses,
                    logCurl,
                    configName,
                    listeners);
        }
    }
}
