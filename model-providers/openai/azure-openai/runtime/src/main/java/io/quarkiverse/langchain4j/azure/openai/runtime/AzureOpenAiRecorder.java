package io.quarkiverse.langchain4j.azure.openai.runtime;

import static io.quarkiverse.langchain4j.runtime.OptionalUtil.firstOrDefault;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Proxy.Type;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.util.TypeLiteral;

import org.jboss.logging.Logger;

import dev.langchain4j.model.audio.AudioTranscriptionModel;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.DisabledChatModel;
import dev.langchain4j.model.chat.DisabledStreamingChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.embedding.DisabledEmbeddingModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.image.DisabledImageModel;
import dev.langchain4j.model.image.ImageModel;
import dev.langchain4j.model.openai.OpenAiResponsesChatModel;
import dev.langchain4j.model.openai.OpenAiResponsesStreamingChatModel;
import io.quarkiverse.langchain4j.ModelBuilderCustomizer;
import io.quarkiverse.langchain4j.ModelName;
import io.quarkiverse.langchain4j.auth.ModelAuthProvider;
import io.quarkiverse.langchain4j.azure.openai.AzureOpenAiAudioTranscriptionModel;
import io.quarkiverse.langchain4j.azure.openai.AzureOpenAiChatModel;
import io.quarkiverse.langchain4j.azure.openai.AzureOpenAiEmbeddingModel;
import io.quarkiverse.langchain4j.azure.openai.AzureOpenAiImageModel;
import io.quarkiverse.langchain4j.azure.openai.AzureOpenAiResponsesChatModel;
import io.quarkiverse.langchain4j.azure.openai.AzureOpenAiResponsesStreamingChatModel;
import io.quarkiverse.langchain4j.azure.openai.AzureOpenAiStreamingChatModel;
import io.quarkiverse.langchain4j.azure.openai.DisabledAudioTranscriptionModel;
import io.quarkiverse.langchain4j.azure.openai.runtime.config.ChatModelConfig;
import io.quarkiverse.langchain4j.azure.openai.runtime.config.LangChain4jAzureOpenAiConfig;
import io.quarkiverse.langchain4j.azure.openai.runtime.config.LangChain4jAzureOpenAiConfig.AzureAiConfig.EndpointType;
import io.quarkiverse.langchain4j.azure.openai.runtime.config.ResponsesChatModelConfig;
import io.quarkiverse.langchain4j.jaxrsclient.JaxRsHttpClientBuilder;
import io.quarkiverse.langchain4j.openai.common.OpenAiRestApi;
import io.quarkiverse.langchain4j.openai.common.QuarkusOpenAiClient;
import io.quarkiverse.langchain4j.openai.common.runtime.AdditionalPropertiesHack;
import io.quarkiverse.langchain4j.runtime.NamedConfigUtil;
import io.quarkus.arc.Arc;
import io.quarkus.arc.SyntheticCreationalContext;
import io.quarkus.runtime.RuntimeValue;
import io.quarkus.runtime.ShutdownContext;
import io.quarkus.runtime.annotations.Recorder;
import io.smallrye.config.ConfigValidationException;
import io.smallrye.config.ConfigValidationException.Problem;

@Recorder
public class AzureOpenAiRecorder {

    static final String AZURE_ENDPOINT_URL_PATTERN = "https://%s.%s/openai/deployments/%s";
    static final String AZURE_V1_ENDPOINT_URL_PATTERN = "https://%s.%s/openai/v1";
    public static final Problem[] EMPTY_PROBLEMS = new Problem[0];

    private static final Logger log = Logger.getLogger(AzureOpenAiRecorder.class);
    private static final TypeLiteral<Instance<ModelBuilderCustomizer<OpenAiResponsesChatModel.Builder>>> RESPONSES_CHAT_MODEL_CUSTOMIZER_TYPE_LITERAL = new TypeLiteral<>() {
    };
    private static final TypeLiteral<Instance<ModelBuilderCustomizer<OpenAiResponsesStreamingChatModel.Builder>>> RESPONSES_STREAMING_CHAT_MODEL_CUSTOMIZER_TYPE_LITERAL = new TypeLiteral<>() {
    };

    private static final TypeLiteral<Instance<ChatModelListener>> CHAT_MODEL_LISTENER_TYPE_LITERAL = new TypeLiteral<>() {
    };
    private static final TypeLiteral<Instance<ModelAuthProvider>> MODEL_AUTH_PROVIDER_TYPE_LITERAL = new TypeLiteral<>() {
    };
    private static final TypeLiteral<Instance<ModelBuilderCustomizer<AzureOpenAiChatModel.Builder>>> CHAT_MODEL_CUSTOMIZER_TYPE_LITERAL = new TypeLiteral<>() {
    };
    private static final TypeLiteral<Instance<ModelBuilderCustomizer<AzureOpenAiStreamingChatModel.Builder>>> STREAMING_CHAT_MODEL_CUSTOMIZER_TYPE_LITERAL = new TypeLiteral<>() {
    };
    private static final TypeLiteral<Instance<ModelBuilderCustomizer<AzureOpenAiEmbeddingModel.Builder>>> EMBEDDING_MODEL_CUSTOMIZER_TYPE_LITERAL = new TypeLiteral<>() {
    };
    private static final TypeLiteral<Instance<ModelBuilderCustomizer<AzureOpenAiImageModel.Builder>>> IMAGE_MODEL_CUSTOMIZER_TYPE_LITERAL = new TypeLiteral<>() {
    };
    private static final TypeLiteral<Instance<ModelBuilderCustomizer<AzureOpenAiAudioTranscriptionModel.Builder>>> AUDIO_TRANSCRIPTION_MODEL_CUSTOMIZER_TYPE_LITERAL = new TypeLiteral<>() {
    };

    private final RuntimeValue<LangChain4jAzureOpenAiConfig> runtimeConfig;

    public AzureOpenAiRecorder(RuntimeValue<LangChain4jAzureOpenAiConfig> runtimeConfig) {
        this.runtimeConfig = runtimeConfig;
    }

    public Function<SyntheticCreationalContext<ChatModel>, ChatModel> chatModel(String configName) {
        LangChain4jAzureOpenAiConfig.AzureAiConfig azureAiConfig = correspondingAzureOpenAiConfig(runtimeConfig.getValue(),
                configName);

        if (azureAiConfig.enableIntegration() && azureAiConfig.chatModel().mode() == ChatModelConfig.Mode.RESPONSES) {
            warnAboutSettingsIgnoredByResponsesApi(azureAiConfig, configName);
            return responsesChatModel(azureAiConfig, configName);
        }

        if (azureAiConfig.enableIntegration()) {
            var chatModelConfig = azureAiConfig.chatModel();
            var adToken = firstOrDefault(null, chatModelConfig.adToken(), azureAiConfig.adToken());
            var apiKey = chatModelApiKey(azureAiConfig);
            var builder = AzureOpenAiChatModel.builder()
                    .endpoint(getEndpoint(azureAiConfig, configName, EndpointType.CHAT))
                    .configName(NamedConfigUtil.isDefault(configName) ? null : configName)
                    .apiKey(apiKey)
                    .adToken(adToken)
                    .modelName(azureAiConfig.deploymentNameFor(EndpointType.CHAT).orElse(null))
                    // .tokenizer(new OpenAiTokenizer("<modelName>")) TODO: Set the tokenizer, it is always null!!
                    .apiVersion(usesV1Endpoint(azureAiConfig, EndpointType.CHAT) ? null
                            : chatModelConfig.apiVersion().orElse(azureAiConfig.apiVersion()))
                    .timeout(azureAiConfig.timeout().orElse(Duration.ofSeconds(10)))
                    .maxRetries(azureAiConfig.maxRetries())
                    .logRequests(firstOrDefault(false, chatModelConfig.logRequests(), azureAiConfig.logRequests()))
                    .logResponses(firstOrDefault(false, chatModelConfig.logResponses(), azureAiConfig.logResponses()))
                    .logCurl(firstOrDefault(false, azureAiConfig.logRequestsCurl()))
                    .temperature(chatModelConfig.temperature().orElse(null))
                    .topP(chatModelConfig.topP().orElse(null))
                    .reasoningEffort(chatModelConfig.reasoningEffort().orElse(null))
                    .presencePenalty(chatModelConfig.presencePenalty())
                    .frequencyPenalty(chatModelConfig.frequencyPenalty())
                    .stop(chatModelConfig.stop().orElse(null))
                    .responseFormat(chatModelConfig.responseFormat().orElse(null));

            azureAiConfig.proxyHost().ifPresent(host -> {
                builder.proxy(new Proxy(
                        Type.valueOf(azureAiConfig.proxyType()),
                        new InetSocketAddress(host, azureAiConfig.proxyPort())));
            });
            if (chatModelConfig.maxTokens().isPresent()) {
                builder.maxTokens(chatModelConfig.maxTokens().get());
            }
            if (chatModelConfig.maxCompletionTokens().isPresent()) {
                builder.maxCompletionTokens(chatModelConfig.maxCompletionTokens().get());
            }

            if (chatModelConfig.seed().isPresent()) {
                builder.seed(chatModelConfig.seed().get());
            }

            return new Function<>() {
                @Override
                public ChatModel apply(SyntheticCreationalContext<ChatModel> context) {
                    throwIfApiKeysNotConfigured(apiKey, adToken, isAuthProviderAvailable(context, configName),
                            configName);

                    builder.listeners(context.getInjectedReference(CHAT_MODEL_LISTENER_TYPE_LITERAL).stream()
                            .collect(Collectors.toList()));
                    ModelBuilderCustomizer.applyCustomizers(
                            context.getInjectedReference(CHAT_MODEL_CUSTOMIZER_TYPE_LITERAL, Any.Literal.INSTANCE),
                            builder, configName);
                    return builder.build();
                }
            };
        } else {
            return new Function<>() {
                @Override
                public ChatModel apply(SyntheticCreationalContext<ChatModel> context) {
                    return new DisabledChatModel();
                }
            };
        }
    }

    public Function<SyntheticCreationalContext<StreamingChatModel>, StreamingChatModel> streamingChatModel(String configName) {
        LangChain4jAzureOpenAiConfig.AzureAiConfig azureAiConfig = correspondingAzureOpenAiConfig(runtimeConfig.getValue(),
                configName);

        if (azureAiConfig.enableIntegration() && azureAiConfig.chatModel().mode() == ChatModelConfig.Mode.RESPONSES) {
            return responsesStreamingChatModel(azureAiConfig, configName);
        }

        if (azureAiConfig.enableIntegration()) {
            ChatModelConfig chatModelConfig = azureAiConfig.chatModel();
            String adToken = firstOrDefault(null, chatModelConfig.adToken(), azureAiConfig.adToken());
            String apiKey = chatModelApiKey(azureAiConfig);

            var builder = AzureOpenAiStreamingChatModel.builder()
                    .endpoint(getEndpoint(azureAiConfig, configName, EndpointType.CHAT))
                    .apiKey(apiKey)
                    .adToken(adToken)
                    .modelName(azureAiConfig.deploymentNameFor(EndpointType.CHAT).orElse(null))
                    .configName(NamedConfigUtil.isDefault(configName) ? null : configName)
                    .apiVersion(usesV1Endpoint(azureAiConfig, EndpointType.CHAT) ? null
                            : chatModelConfig.apiVersion().orElse(azureAiConfig.apiVersion()))
                    .timeout(azureAiConfig.timeout().orElse(Duration.ofSeconds(10)))
                    .logRequests(firstOrDefault(false, chatModelConfig.logRequests(), azureAiConfig.logRequests()))
                    .logResponses(firstOrDefault(false, chatModelConfig.logResponses(), azureAiConfig.logResponses()))
                    .logCurl(firstOrDefault(false, azureAiConfig.logRequestsCurl()))
                    .temperature(chatModelConfig.temperature().orElse(null))
                    .topP(chatModelConfig.topP().orElse(null))
                    .reasoningEffort(chatModelConfig.reasoningEffort().orElse(null))
                    .presencePenalty(chatModelConfig.presencePenalty())
                    .frequencyPenalty(chatModelConfig.frequencyPenalty())
                    .stop(chatModelConfig.stop().orElse(null))
                    .responseFormat(chatModelConfig.responseFormat().orElse(null));

            azureAiConfig.proxyHost().ifPresent(host -> {
                builder.proxy(new Proxy(
                        Type.valueOf(azureAiConfig.proxyType()),
                        new InetSocketAddress(host, azureAiConfig.proxyPort())));
            });

            if (chatModelConfig.maxTokens().isPresent()) {
                builder.maxTokens(chatModelConfig.maxTokens().get());
            }
            if (chatModelConfig.maxCompletionTokens().isPresent()) {
                builder.maxCompletionTokens(chatModelConfig.maxCompletionTokens().get());
            }

            if (chatModelConfig.seed().isPresent()) {
                builder.seed(chatModelConfig.seed().get());
            }

            return new Function<>() {
                @Override
                public StreamingChatModel apply(SyntheticCreationalContext<StreamingChatModel> context) {
                    throwIfApiKeysNotConfigured(apiKey, adToken, isAuthProviderAvailable(context, configName),
                            configName);
                    builder.listeners(context.getInjectedReference(CHAT_MODEL_LISTENER_TYPE_LITERAL).stream()
                            .collect(Collectors.toList()));
                    ModelBuilderCustomizer.applyCustomizers(
                            context.getInjectedReference(STREAMING_CHAT_MODEL_CUSTOMIZER_TYPE_LITERAL,
                                    Any.Literal.INSTANCE),
                            builder, configName);
                    return builder.build();
                }
            };
        } else {
            return new Function<>() {
                @Override
                public StreamingChatModel apply(SyntheticCreationalContext<StreamingChatModel> context) {
                    return new DisabledStreamingChatModel();
                }
            };
        }
    }

    public Function<SyntheticCreationalContext<EmbeddingModel>, EmbeddingModel> embeddingModel(String configName) {
        LangChain4jAzureOpenAiConfig.AzureAiConfig azureAiConfig = correspondingAzureOpenAiConfig(runtimeConfig.getValue(),
                configName);

        if (azureAiConfig.enableIntegration()) {
            var embeddingModelConfig = azureAiConfig.embeddingModel();
            var apiKey = firstOrDefault(null, embeddingModelConfig.apiKey(), azureAiConfig.apiKey());
            var adToken = firstOrDefault(null, embeddingModelConfig.adToken(), azureAiConfig.adToken());
            var builder = AzureOpenAiEmbeddingModel.builder()
                    .endpoint(getEndpoint(azureAiConfig, configName, EndpointType.EMBEDDING))
                    .apiKey(apiKey)
                    .adToken(adToken)
                    .configName(NamedConfigUtil.isDefault(configName) ? null : configName)
                    .modelName(azureAiConfig.deploymentNameFor(EndpointType.EMBEDDING).orElse(null))
                    .apiVersion(usesV1Endpoint(azureAiConfig, EndpointType.EMBEDDING) ? null
                            : embeddingModelConfig.apiVersion().orElse(azureAiConfig.apiVersion()))
                    .timeout(azureAiConfig.timeout().orElse(Duration.ofSeconds(10)))
                    .maxRetries(azureAiConfig.maxRetries())
                    .logRequests(firstOrDefault(false, embeddingModelConfig.logRequests(), azureAiConfig.logRequests()))
                    .logResponses(firstOrDefault(false, embeddingModelConfig.logResponses(), azureAiConfig.logResponses()));

            azureAiConfig.proxyHost().ifPresent(host -> {
                builder.proxy(new Proxy(
                        Type.valueOf(azureAiConfig.proxyType()),
                        new InetSocketAddress(host, azureAiConfig.proxyPort())));
            });

            return new Function<>() {
                @Override
                public EmbeddingModel apply(SyntheticCreationalContext<EmbeddingModel> context) {
                    throwIfApiKeysNotConfigured(apiKey, adToken, isAuthProviderAvailable(context, configName),
                            configName);
                    ModelBuilderCustomizer.applyCustomizers(
                            context.getInjectedReference(EMBEDDING_MODEL_CUSTOMIZER_TYPE_LITERAL, Any.Literal.INSTANCE),
                            builder, configName);
                    return builder.build();
                }
            };
        } else {
            return new Function<>() {
                @Override
                public EmbeddingModel apply(SyntheticCreationalContext<EmbeddingModel> context) {
                    return new DisabledEmbeddingModel();
                }
            };
        }
    }

    public Function<SyntheticCreationalContext<ImageModel>, ImageModel> imageModel(String configName) {
        LangChain4jAzureOpenAiConfig.AzureAiConfig azureAiConfig = correspondingAzureOpenAiConfig(runtimeConfig.getValue(),
                configName);

        if (azureAiConfig.enableIntegration()) {
            var imageModelConfig = azureAiConfig.imageModel();
            var apiKey = firstOrDefault(null, imageModelConfig.apiKey(), azureAiConfig.apiKey());
            var adToken = firstOrDefault(null, imageModelConfig.adToken(), azureAiConfig.adToken());
            var builder = AzureOpenAiImageModel.builder()
                    .endpoint(getEndpoint(azureAiConfig, configName, EndpointType.IMAGE))
                    .apiKey(apiKey)
                    .adToken(adToken)
                    .apiVersion(imageModelConfig.apiVersion().orElse(azureAiConfig.apiVersion()))
                    .timeout(azureAiConfig.timeout().orElse(Duration.ofSeconds(10)))
                    .maxRetries(azureAiConfig.maxRetries())
                    .logRequests(firstOrDefault(false, imageModelConfig.logRequests(), azureAiConfig.logRequests()))
                    .logResponses(firstOrDefault(false, imageModelConfig.logResponses(), azureAiConfig.logResponses()))
                    .logCurl(firstOrDefault(false, azureAiConfig.logRequestsCurl()))
                    .modelName(imageModelConfig.modelName())
                    .configName(NamedConfigUtil.isDefault(configName) ? null : configName)
                    .size(imageModelConfig.size())
                    .quality(imageModelConfig.quality().orElse(null))
                    .user(imageModelConfig.user());

            imageModelConfig.outputFormat().ifPresent(builder::outputFormat);
            imageModelConfig.background().ifPresent(builder::background);
            imageModelConfig.outputCompression().ifPresent(builder::outputCompression);

            // we persist if the directory was set explicitly and the boolean flag was not set to false
            // or if the boolean flag was set explicitly to true
            Optional<Path> persistDirectory = Optional.empty();
            if (imageModelConfig.persist().isPresent()) {
                if (imageModelConfig.persist().get()) {
                    persistDirectory = imageModelConfig.persistDirectory().or(new Supplier<>() {
                        @Override
                        public Optional<? extends Path> get() {
                            return Optional.of(Paths.get(System.getProperty("java.io.tmpdir"), "dall-e-images"));
                        }
                    });
                }
            } else {
                if (imageModelConfig.persistDirectory().isPresent()) {
                    persistDirectory = imageModelConfig.persistDirectory();
                }
            }

            builder.persistDirectory(persistDirectory);

            return new Function<>() {
                @Override
                public ImageModel apply(SyntheticCreationalContext<ImageModel> context) {
                    throwIfApiKeysNotConfigured(apiKey, adToken, isAuthProviderAvailable(context, configName),
                            configName);
                    ModelBuilderCustomizer.applyCustomizers(
                            context.getInjectedReference(IMAGE_MODEL_CUSTOMIZER_TYPE_LITERAL, Any.Literal.INSTANCE),
                            builder, configName);
                    return builder.build();
                }
            };
        } else {
            return new Function<>() {
                @Override
                public ImageModel apply(SyntheticCreationalContext<ImageModel> context) {
                    return new DisabledImageModel();
                }
            };
        }
    }

    public Function<SyntheticCreationalContext<AudioTranscriptionModel>, AudioTranscriptionModel> audioTranscriptionModel(
            String configName) {
        LangChain4jAzureOpenAiConfig.AzureAiConfig azureAiConfig = correspondingAzureOpenAiConfig(runtimeConfig.getValue(),
                configName);

        if (azureAiConfig.enableIntegration()) {
            var audioTranscriptionModelConfig = azureAiConfig.audioTranscriptionModel();
            var apiKey = firstOrDefault(null, audioTranscriptionModelConfig.apiKey(), azureAiConfig.apiKey());
            var adToken = firstOrDefault(null, audioTranscriptionModelConfig.adToken(), azureAiConfig.adToken());
            var builder = AzureOpenAiAudioTranscriptionModel.builder()
                    .endpoint(getEndpoint(azureAiConfig, configName, EndpointType.AUDIO_TRANSCRIPTION))
                    .apiKey(apiKey)
                    .adToken(adToken)
                    .apiVersion(audioTranscriptionModelConfig.apiVersion().orElse(azureAiConfig.apiVersion()))
                    .timeout(azureAiConfig.timeout().orElse(Duration.ofSeconds(10)))
                    .maxRetries(azureAiConfig.maxRetries())
                    .logRequests(
                            firstOrDefault(false, audioTranscriptionModelConfig.logRequests(), azureAiConfig.logRequests()))
                    .logResponses(
                            firstOrDefault(false, audioTranscriptionModelConfig.logResponses(), azureAiConfig.logResponses()))
                    .logCurl(firstOrDefault(false, azureAiConfig.logRequestsCurl()))
                    .modelName(audioTranscriptionModelConfig.modelName())
                    .configName(NamedConfigUtil.isDefault(configName) ? null : configName);

            return new Function<>() {
                @Override
                public AudioTranscriptionModel apply(SyntheticCreationalContext<AudioTranscriptionModel> context) {
                    throwIfApiKeysNotConfigured(apiKey, adToken, isAuthProviderAvailable(context, configName),
                            configName);
                    ModelBuilderCustomizer.applyCustomizers(
                            context.getInjectedReference(AUDIO_TRANSCRIPTION_MODEL_CUSTOMIZER_TYPE_LITERAL,
                                    Any.Literal.INSTANCE),
                            builder, configName);
                    return builder.build();
                }
            };
        } else {
            return new Function<>() {
                @Override
                public AudioTranscriptionModel apply(SyntheticCreationalContext<AudioTranscriptionModel> context) {
                    return new DisabledAudioTranscriptionModel();
                }
            };
        }
    }

    private Function<SyntheticCreationalContext<ChatModel>, ChatModel> responsesChatModel(
            LangChain4jAzureOpenAiConfig.AzureAiConfig azureAiConfig, String configName) {
        ChatModelConfig chatModelConfig = azureAiConfig.chatModel();
        ResponsesChatModelConfig responsesConfig = chatModelConfig.responses();
        String apiKey = firstOrDefault(null, chatModelConfig.apiKey(), azureAiConfig.apiKey());
        String adToken = firstOrDefault(null, chatModelConfig.adToken(), azureAiConfig.adToken());
        JaxRsHttpClientBuilder httpClientBuilder = responsesHttpClientBuilder(azureAiConfig);

        var builder = OpenAiResponsesChatModel.builder()
                .httpClientBuilder(httpClientBuilder)
                .baseUrl(responsesBaseUrl(azureAiConfig, configName))
                .modelName(azureAiConfig.deploymentNameFor(EndpointType.CHAT).orElse(null))
                .customHeaders(responsesAuthHeaders(apiKey, adToken))
                .logRequests(firstOrDefault(false, chatModelConfig.logRequests(), azureAiConfig.logRequests()))
                .logResponses(firstOrDefault(false, chatModelConfig.logResponses(), azureAiConfig.logResponses()));

        if (chatModelConfig.temperature().isPresent()) {
            builder.temperature(chatModelConfig.temperature().get());
        }
        if (chatModelConfig.topP().isPresent()) {
            builder.topP(chatModelConfig.topP().get());
        }
        if (chatModelConfig.reasoningEffort().isPresent()) {
            builder.reasoningEffort(chatModelConfig.reasoningEffort().get());
        }
        if (chatModelConfig.responseFormat().isPresent()) {
            builder.responseFormat(toResponseFormat(chatModelConfig.responseFormat().get()));
        }
        resolveMaxOutputTokens(chatModelConfig).ifPresent(builder::maxOutputTokens);
        if (responsesConfig.store().isPresent()) {
            builder.store(responsesConfig.store().get());
        }
        if (responsesConfig.previousResponseId().isPresent()) {
            builder.previousResponseId(responsesConfig.previousResponseId().get());
        }
        if (responsesConfig.reasoningSummary().isPresent()) {
            builder.reasoningSummary(responsesConfig.reasoningSummary().get());
        }
        if (responsesConfig.maxToolCalls().isPresent()) {
            builder.maxToolCalls(responsesConfig.maxToolCalls().get());
        }
        if (responsesConfig.parallelToolCalls().isPresent()) {
            builder.parallelToolCalls(responsesConfig.parallelToolCalls().get());
        }
        if (responsesConfig.include().isPresent()) {
            builder.include(responsesConfig.include().get());
        }
        if (responsesConfig.truncation().isPresent()) {
            builder.truncation(responsesConfig.truncation().get());
        }
        if (responsesConfig.textVerbosity().isPresent()) {
            builder.textVerbosity(responsesConfig.textVerbosity().get());
        }
        if (responsesConfig.promptCacheKey().isPresent()) {
            builder.promptCacheKey(responsesConfig.promptCacheKey().get());
        }
        if (responsesConfig.promptCacheRetention().isPresent()) {
            builder.promptCacheRetention(responsesConfig.promptCacheRetention().get());
        }
        if (responsesConfig.safetyIdentifier().isPresent()) {
            builder.safetyIdentifier(responsesConfig.safetyIdentifier().get());
        }
        if (responsesConfig.topLogprobs().isPresent()) {
            builder.topLogprobs(responsesConfig.topLogprobs().get());
        }
        if (responsesConfig.strictTools().isPresent()) {
            builder.strictTools(responsesConfig.strictTools().get());
        }

        return new Function<>() {
            @Override
            public ChatModel apply(SyntheticCreationalContext<ChatModel> context) {
                throwIfApiKeysNotConfigured(apiKey, adToken, isAuthProviderAvailable(context, configName), configName);
                builder.listeners(context.getInjectedReference(CHAT_MODEL_LISTENER_TYPE_LITERAL).stream()
                        .collect(Collectors.toList()));
                ModelAuthProvider.resolve(configName)
                        .ifPresent(provider -> httpClientBuilder
                                .addClientProvider(new OpenAiRestApi.OpenAIRestAPIFilter(provider)));
                ModelBuilderCustomizer.applyCustomizers(
                        context.getInjectedReference(RESPONSES_CHAT_MODEL_CUSTOMIZER_TYPE_LITERAL, Any.Literal.INSTANCE),
                        builder, configName);
                return new AzureOpenAiResponsesChatModel(builder.build());
            }
        };
    }

    private Function<SyntheticCreationalContext<StreamingChatModel>, StreamingChatModel> responsesStreamingChatModel(
            LangChain4jAzureOpenAiConfig.AzureAiConfig azureAiConfig, String configName) {
        ChatModelConfig chatModelConfig = azureAiConfig.chatModel();
        ResponsesChatModelConfig responsesConfig = chatModelConfig.responses();
        String apiKey = firstOrDefault(null, chatModelConfig.apiKey(), azureAiConfig.apiKey());
        String adToken = firstOrDefault(null, chatModelConfig.adToken(), azureAiConfig.adToken());
        JaxRsHttpClientBuilder httpClientBuilder = responsesHttpClientBuilder(azureAiConfig);

        var builder = OpenAiResponsesStreamingChatModel.builder()
                .httpClientBuilder(httpClientBuilder)
                .baseUrl(responsesBaseUrl(azureAiConfig, configName))
                .modelName(azureAiConfig.deploymentNameFor(EndpointType.CHAT).orElse(null))
                .customHeaders(responsesAuthHeaders(apiKey, adToken))
                .logRequests(firstOrDefault(false, chatModelConfig.logRequests(), azureAiConfig.logRequests()))
                .logResponses(firstOrDefault(false, chatModelConfig.logResponses(), azureAiConfig.logResponses()));

        if (chatModelConfig.temperature().isPresent()) {
            builder.temperature(chatModelConfig.temperature().get());
        }
        if (chatModelConfig.topP().isPresent()) {
            builder.topP(chatModelConfig.topP().get());
        }
        if (chatModelConfig.reasoningEffort().isPresent()) {
            builder.reasoningEffort(chatModelConfig.reasoningEffort().get());
        }
        if (chatModelConfig.responseFormat().isPresent()) {
            builder.responseFormat(toResponseFormat(chatModelConfig.responseFormat().get()));
        }
        resolveMaxOutputTokens(chatModelConfig).ifPresent(builder::maxOutputTokens);
        if (responsesConfig.store().isPresent()) {
            builder.store(responsesConfig.store().get());
        }
        if (responsesConfig.previousResponseId().isPresent()) {
            builder.previousResponseId(responsesConfig.previousResponseId().get());
        }
        if (responsesConfig.reasoningSummary().isPresent()) {
            builder.reasoningSummary(responsesConfig.reasoningSummary().get());
        }
        if (responsesConfig.maxToolCalls().isPresent()) {
            builder.maxToolCalls(responsesConfig.maxToolCalls().get());
        }
        if (responsesConfig.parallelToolCalls().isPresent()) {
            builder.parallelToolCalls(responsesConfig.parallelToolCalls().get());
        }
        if (responsesConfig.include().isPresent()) {
            builder.include(responsesConfig.include().get());
        }
        if (responsesConfig.truncation().isPresent()) {
            builder.truncation(responsesConfig.truncation().get());
        }
        if (responsesConfig.textVerbosity().isPresent()) {
            builder.textVerbosity(responsesConfig.textVerbosity().get());
        }
        if (responsesConfig.promptCacheKey().isPresent()) {
            builder.promptCacheKey(responsesConfig.promptCacheKey().get());
        }
        if (responsesConfig.promptCacheRetention().isPresent()) {
            builder.promptCacheRetention(responsesConfig.promptCacheRetention().get());
        }
        if (responsesConfig.safetyIdentifier().isPresent()) {
            builder.safetyIdentifier(responsesConfig.safetyIdentifier().get());
        }
        if (responsesConfig.topLogprobs().isPresent()) {
            builder.topLogprobs(responsesConfig.topLogprobs().get());
        }
        if (responsesConfig.strictTools().isPresent()) {
            builder.strictTools(responsesConfig.strictTools().get());
        }
        if (responsesConfig.streamIncludeObfuscation().isPresent()) {
            builder.streamIncludeObfuscation(responsesConfig.streamIncludeObfuscation().get());
        }

        return new Function<>() {
            @Override
            public StreamingChatModel apply(SyntheticCreationalContext<StreamingChatModel> context) {
                throwIfApiKeysNotConfigured(apiKey, adToken, isAuthProviderAvailable(context, configName), configName);
                builder.listeners(context.getInjectedReference(CHAT_MODEL_LISTENER_TYPE_LITERAL).stream()
                        .collect(Collectors.toList()));
                ModelAuthProvider.resolve(configName)
                        .ifPresent(provider -> httpClientBuilder
                                .addClientProvider(new OpenAiRestApi.OpenAIRestAPIFilter(provider)));
                ModelBuilderCustomizer.applyCustomizers(
                        context.getInjectedReference(RESPONSES_STREAMING_CHAT_MODEL_CUSTOMIZER_TYPE_LITERAL,
                                Any.Literal.INSTANCE),
                        builder, configName);
                return new AzureOpenAiResponsesStreamingChatModel(builder.build());
            }
        };
    }

    private static JaxRsHttpClientBuilder responsesHttpClientBuilder(LangChain4jAzureOpenAiConfig.AzureAiConfig azureAiConfig) {
        JaxRsHttpClientBuilder httpClientBuilder = new JaxRsHttpClientBuilder();
        Duration timeout = azureAiConfig.timeout().orElse(Duration.ofSeconds(10));
        httpClientBuilder.connectTimeout(timeout);
        httpClientBuilder.readTimeout(timeout);
        azureAiConfig.proxyHost().ifPresent(host -> httpClientBuilder.proxy(new Proxy(
                Type.valueOf(azureAiConfig.proxyType()),
                new InetSocketAddress(host, azureAiConfig.proxyPort()))));
        return httpClientBuilder;
    }

    /**
     * The Responses API is only served on the {@code v1} endpoints ({@code .../openai/v1/responses}).
     */
    static String responsesBaseUrl(LangChain4jAzureOpenAiConfig.AzureAiConfig azureAiConfig, String configName) {
        if (!usesV1Endpoint(azureAiConfig, EndpointType.CHAT)) {
            String prefix = "quarkus.langchain4j.azure-openai" + propertyPrefix(configName);
            throw new ConfigValidationException(new Problem[] { new Problem(String.format(
                    "%schat-model.mode=responses requires %sendpoint-style=v1: the Responses API is only available on the"
                            + " v1 endpoints",
                    prefix, prefix)) });
        }
        String endpoint = getEndpoint(azureAiConfig, configName, EndpointType.CHAT);
        return endpoint.endsWith("/") ? endpoint.substring(0, endpoint.length() - 1) : endpoint;
    }

    /**
     * An API key goes in Azure's {@code api-key} header, a Microsoft Entra ID token in the {@code Authorization} header. When
     * neither is configured, a {@link ModelAuthProvider} sets the {@code Authorization} header.
     */
    static Map<String, String> responsesAuthHeaders(String apiKey, String adToken) {
        if (apiKey != null) {
            return Map.of("api-key", apiKey);
        }
        if (adToken != null) {
            return Map.of("Authorization", "Bearer " + adToken);
        }
        return Map.of();
    }

    /**
     * The Responses API has a single output limit; when it is not configured, {@code chat-model.max-tokens} is used so that
     * an existing configuration keeps capping the output after the mode switch.
     */
    private static Optional<Integer> resolveMaxOutputTokens(ChatModelConfig chatModelConfig) {
        return chatModelConfig.responses().maxOutputTokens().or(chatModelConfig::maxTokens);
    }

    private static ResponseFormat toResponseFormat(String responseFormat) {
        if ("text".equalsIgnoreCase(responseFormat)) {
            return ResponseFormat.TEXT;
        }
        // Everything else (json, json_object, json_schema) maps to JSON structured output
        return ResponseFormat.JSON;
    }

    /**
     * Settings of the Chat Completions path that have no counterpart on the Responses API. The penalties default to 0, so
     * only a non-zero value counts as explicitly set.
     */
    private static void warnAboutSettingsIgnoredByResponsesApi(LangChain4jAzureOpenAiConfig.AzureAiConfig azureAiConfig,
            String configName) {
        ChatModelConfig chatModelConfig = azureAiConfig.chatModel();
        List<String> ignored = new ArrayList<>();
        if (chatModelConfig.presencePenalty() != 0) {
            ignored.add("chat-model.presence-penalty");
        }
        if (chatModelConfig.frequencyPenalty() != 0) {
            ignored.add("chat-model.frequency-penalty");
        }
        if (chatModelConfig.seed().isPresent()) {
            ignored.add("chat-model.seed");
        }
        if (azureAiConfig.logRequestsCurl().orElse(false)) {
            ignored.add("log-requests-curl");
        }
        if (azureAiConfig.maxRetries() > 1) {
            ignored.add("max-retries");
        }
        if (!ignored.isEmpty()) {
            String modelLabel = NamedConfigUtil.isDefault(configName) ? "" : " '" + configName + "'";
            log.warnf("Azure OpenAI chat model%s: the following settings are not supported by the Responses API and will be"
                    + " ignored: %s. Set quarkus.langchain4j.azure-openai%schat-model.mode=chat-completion to keep using them.",
                    modelLabel, String.join(", ", ignored), propertyPrefix(configName));
        }
    }

    private static String propertyPrefix(String configName) {
        return NamedConfigUtil.isDefault(configName) ? "." : ("." + configName + ".");
    }

    static String getEndpoint(LangChain4jAzureOpenAiConfig.AzureAiConfig azureAiConfig, String configName, EndpointType type) {
        var endpoint = azureAiConfig.endPointFor(type);

        if (endpoint.isPresent() && !endpoint.get().trim().isBlank()) {
            if (usesV1Endpoint(azureAiConfig, type) && azureAiConfig.deploymentNameFor(type).isEmpty()) {
                // the v1 endpoint has no deployment in its path, so the deployment name is sent as the request's model
                throw new ConfigValidationException(new Problem[] { createConfigProblem("deployment-name", configName) });
            }
            return endpoint.get();
        }
        return constructEndpointFromConfig(azureAiConfig, configName, type);
    }

    static boolean usesV1Endpoint(LangChain4jAzureOpenAiConfig.AzureAiConfig azureAiConfig, EndpointType type) {
        return azureAiConfig.endpointStyle() == LangChain4jAzureOpenAiConfig.AzureAiConfig.EndpointStyle.V1
                && (type == EndpointType.CHAT || type == EndpointType.EMBEDDING);
    }

    private static String constructEndpointFromConfig(
            LangChain4jAzureOpenAiConfig.AzureAiConfig azureAiConfig,
            String configName,
            EndpointType type) {
        var resourceName = azureAiConfig.resourceNameFor(type);
        var domainName = azureAiConfig.domainNameFor(type);
        var deploymentName = azureAiConfig.deploymentNameFor(type);

        if (resourceName.isEmpty() || deploymentName.isEmpty() || domainName.isEmpty()) {
            List<Problem> configProblems = new ArrayList<>();

            if (resourceName.isEmpty()) {
                configProblems.add(createConfigProblem("resource-name", configName));
            }

            if (deploymentName.isEmpty()) {
                configProblems.add(createConfigProblem("deployment-name", configName));
            }

            if (domainName.isEmpty()) {
                configProblems.add(createConfigProblem("domain-name", configName));
            }

            throw new ConfigValidationException(configProblems.toArray(EMPTY_PROBLEMS));
        }

        if (usesV1Endpoint(azureAiConfig, type)) {
            return String.format(AZURE_V1_ENDPOINT_URL_PATTERN, resourceName.get(), domainName.get());
        }
        return String.format(AZURE_ENDPOINT_URL_PATTERN, resourceName.get(), domainName.get(), deploymentName.get());
    }

    private LangChain4jAzureOpenAiConfig.AzureAiConfig correspondingAzureOpenAiConfig(
            LangChain4jAzureOpenAiConfig runtimeConfig,
            String configName) {
        LangChain4jAzureOpenAiConfig.AzureAiConfig azureAiConfig;
        if (NamedConfigUtil.isDefault(configName)) {
            azureAiConfig = runtimeConfig.defaultConfig();
        } else {
            azureAiConfig = runtimeConfig.namedConfig().get(configName);
        }
        return azureAiConfig;
    }

    /**
     * The api-key of the chat models. A {@code chat-model.ad-token} overrides any api-key, as documented on
     * {@link ChatModelConfig#adToken()}, so that it can be combined with a top-level api-key used by the other models.
     */
    private static String chatModelApiKey(LangChain4jAzureOpenAiConfig.AzureAiConfig azureAiConfig) {
        ChatModelConfig chatModelConfig = azureAiConfig.chatModel();
        if (chatModelConfig.adToken().isPresent()) {
            return null;
        }
        return firstOrDefault(null, chatModelConfig.apiKey(), azureAiConfig.apiKey());
    }

    private void throwIfApiKeysNotConfigured(String apiKey, String adToken, boolean authProviderAvailable, String configName) {
        if ((apiKey != null) == (adToken != null) && !authProviderAvailable) {
            throw new ConfigValidationException(createKeyMisconfigurationProblem(configName));
        }
    }

    private ConfigValidationException.Problem[] createKeyMisconfigurationProblem(String configName) {
        return new ConfigValidationException.Problem[] {
                new ConfigValidationException.Problem(
                        String.format(
                                "SRCFG00014: Exactly of the configuration properties must be present: quarkus.langchain4j.azure-openai%s%s or quarkus.langchain4j.azure-openai%s%s",
                                io.quarkiverse.langchain4j.runtime.NamedConfigUtil.isDefault(configName) ? "."
                                        : ("." + configName + "."),
                                "api-key",
                                NamedConfigUtil.isDefault(configName) ? "." : ("." + configName + "."), "ad-token"))
        };
    }

    private static ConfigValidationException.Problem createConfigProblem(String key, String configName) {
        return new ConfigValidationException.Problem(String.format(
                "SRCFG00014: The config property quarkus.langchain4j.azure-openai%s%s is required but it could not be found in any config source",
                NamedConfigUtil.isDefault(configName) ? "." : ("." + configName + "."), key));
    }

    private static <T> boolean isAuthProviderAvailable(SyntheticCreationalContext<T> context, String configName) {
        // a provider qualified with the model's name counts too, as in the openai extension
        if (!NamedConfigUtil.isDefault(configName)
                && Arc.container().instance(ModelAuthProvider.class, ModelName.Literal.of(configName)).isAvailable()) {
            return true;
        }
        return context.getInjectedReference(MODEL_AUTH_PROVIDER_TYPE_LITERAL).isResolvable();
    }

    public void cleanUp(ShutdownContext shutdown) {
        AdditionalPropertiesHack.reset();
        shutdown.addShutdownTask(new Runnable() {
            @Override
            public void run() {
                QuarkusOpenAiClient.clearCache();
            }
        });
    }

}
