package io.quarkiverse.langchain4j.azure.openai.runtime;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import io.quarkiverse.langchain4j.azure.openai.runtime.config.AudioTranscriptionModelConfig;
import io.quarkiverse.langchain4j.azure.openai.runtime.config.ChatModelConfig;
import io.quarkiverse.langchain4j.azure.openai.runtime.config.EmbeddingModelConfig;
import io.quarkiverse.langchain4j.azure.openai.runtime.config.ImageModelConfig;
import io.quarkiverse.langchain4j.azure.openai.runtime.config.LangChain4jAzureOpenAiConfig;
import io.quarkiverse.langchain4j.azure.openai.runtime.config.ResponsesChatModelConfig;
import io.quarkiverse.langchain4j.runtime.NamedConfigUtil;
import io.smallrye.config.ConfigValidationException;
import io.smallrye.config.ConfigValidationException.Problem;

class AzureOpenAiRecorderEndpointTests {

    private static final String CONFIG_ERROR_MESSAGE_TEMPLATE = "SRCFG00014: The config property quarkus.langchain4j.azure-openai.%s is required but it could not be found in any config source";

    LangChain4jAzureOpenAiConfig.AzureAiConfig config = spy(CustomAzureAiConfig.class);

    @Test
    void noEndpointConfigSet() {
        var configValidationException = catchThrowableOfType(ConfigValidationException.class,
                () -> AzureOpenAiRecorder.getEndpoint(this.config,
                        NamedConfigUtil.DEFAULT_NAME, LangChain4jAzureOpenAiConfig.AzureAiConfig.EndpointType.CHAT));

        assertThat(configValidationException.getProblemCount())
                .isEqualTo(2);

        assertThat(configValidationException.getProblem(0))
                .isNotNull()
                .extracting(Problem::getMessage)
                .isEqualTo(String.format(CONFIG_ERROR_MESSAGE_TEMPLATE, "resource-name"));

        assertThat(configValidationException.getProblem(1))
                .isNotNull()
                .extracting(Problem::getMessage)
                .isEqualTo(String.format(CONFIG_ERROR_MESSAGE_TEMPLATE, "deployment-name"));
    }

    @Test
    void onlyResourceNameSet() {
        doReturn(Optional.of("resource-name"))
                .when(this.config)
                .resourceName();

        var configValidationException = catchThrowableOfType(ConfigValidationException.class,
                () -> AzureOpenAiRecorder.getEndpoint(this.config,
                        NamedConfigUtil.DEFAULT_NAME, LangChain4jAzureOpenAiConfig.AzureAiConfig.EndpointType.CHAT));

        assertThat(configValidationException.getProblemCount())
                .isEqualTo(1);

        assertThat(configValidationException.getProblem(0))
                .isNotNull()
                .extracting(Problem::getMessage)
                .isEqualTo(String.format(CONFIG_ERROR_MESSAGE_TEMPLATE, "deployment-name"));
    }

    @Test
    void onlyDeploymentNameSet() {
        doReturn(Optional.of("deployment-name"))
                .when(this.config)
                .deploymentName();

        var configValidationException = catchThrowableOfType(ConfigValidationException.class,
                () -> AzureOpenAiRecorder.getEndpoint(this.config,
                        NamedConfigUtil.DEFAULT_NAME, LangChain4jAzureOpenAiConfig.AzureAiConfig.EndpointType.CHAT));

        assertThat(configValidationException.getProblemCount())
                .isEqualTo(1);

        assertThat(configValidationException.getProblem(0))
                .isNotNull()
                .extracting(Problem::getMessage)
                .isEqualTo(String.format(CONFIG_ERROR_MESSAGE_TEMPLATE, "resource-name"));
    }

    @Test
    void endpointSet() {
        doReturn(Optional.of("https://somewhere.com"))
                .when(this.config)
                .endpoint();

        assertThat(AzureOpenAiRecorder.getEndpoint(this.config, NamedConfigUtil.DEFAULT_NAME,
                LangChain4jAzureOpenAiConfig.AzureAiConfig.EndpointType.CHAT))
                .isNotNull()
                .isEqualTo("https://somewhere.com");
    }

    @Test
    void resourceNameAndDeploymentNameSet() {
        doReturn(Optional.of("resourceName"))
                .when(this.config)
                .resourceName();

        doReturn(Optional.of("domainName"))
                .when(this.config)
                .domainName();

        doReturn(Optional.of("deploymentName"))
                .when(this.config)
                .deploymentName();

        assertThat(AzureOpenAiRecorder.getEndpoint(this.config, NamedConfigUtil.DEFAULT_NAME,
                LangChain4jAzureOpenAiConfig.AzureAiConfig.EndpointType.CHAT))
                .isNotNull()
                .isEqualTo(String.format(AzureOpenAiRecorder.AZURE_ENDPOINT_URL_PATTERN, "resourceName",
                        "domainName", "deploymentName"));
    }

    @Test
    void v1EndpointStyleConstructsV1Endpoint() {
        useV1EndpointStyle();
        doReturn(Optional.of("resourceName"))
                .when(this.config)
                .resourceName();
        doReturn(Optional.of("deploymentName"))
                .when(this.config)
                .deploymentName();

        assertThat(AzureOpenAiRecorder.getEndpoint(this.config, NamedConfigUtil.DEFAULT_NAME,
                LangChain4jAzureOpenAiConfig.AzureAiConfig.EndpointType.CHAT))
                .isEqualTo("https://resourceName.domainName/openai/v1");
        assertThat(AzureOpenAiRecorder.getEndpoint(this.config, NamedConfigUtil.DEFAULT_NAME,
                LangChain4jAzureOpenAiConfig.AzureAiConfig.EndpointType.EMBEDDING))
                .isEqualTo("https://resourceName.domainName/openai/v1");
    }

    @Test
    void v1EndpointStyleKeepsDeploymentEndpointsForImageAndAudio() {
        useV1EndpointStyle();
        doReturn(Optional.of("resourceName"))
                .when(this.config)
                .resourceName();
        doReturn(Optional.of("deploymentName"))
                .when(this.config)
                .deploymentName();

        String deploymentEndpoint = String.format(AzureOpenAiRecorder.AZURE_ENDPOINT_URL_PATTERN, "resourceName",
                "domainName", "deploymentName");
        assertThat(AzureOpenAiRecorder.getEndpoint(this.config, NamedConfigUtil.DEFAULT_NAME,
                LangChain4jAzureOpenAiConfig.AzureAiConfig.EndpointType.IMAGE))
                .isEqualTo(deploymentEndpoint);
        assertThat(AzureOpenAiRecorder.getEndpoint(this.config, NamedConfigUtil.DEFAULT_NAME,
                LangChain4jAzureOpenAiConfig.AzureAiConfig.EndpointType.AUDIO_TRANSCRIPTION))
                .isEqualTo(deploymentEndpoint);
    }

    @Test
    void v1EndpointStyleWithExplicitEndpoint() {
        useV1EndpointStyle();
        doReturn(Optional.of("https://somewhere.com/openai/v1"))
                .when(this.config)
                .endpoint();
        doReturn(Optional.of("deploymentName"))
                .when(this.config)
                .deploymentName();

        assertThat(AzureOpenAiRecorder.getEndpoint(this.config, NamedConfigUtil.DEFAULT_NAME,
                LangChain4jAzureOpenAiConfig.AzureAiConfig.EndpointType.CHAT))
                .isEqualTo("https://somewhere.com/openai/v1");
    }

    @Test
    void v1EndpointStyleWithExplicitEndpointRequiresDeploymentName() {
        useV1EndpointStyle();
        doReturn(Optional.of("https://somewhere.com/openai/v1"))
                .when(this.config)
                .endpoint();

        var configValidationException = catchThrowableOfType(ConfigValidationException.class,
                () -> AzureOpenAiRecorder.getEndpoint(this.config,
                        NamedConfigUtil.DEFAULT_NAME, LangChain4jAzureOpenAiConfig.AzureAiConfig.EndpointType.CHAT));

        assertThat(configValidationException.getProblemCount())
                .isEqualTo(1);
        assertThat(configValidationException.getProblem(0))
                .extracting(Problem::getMessage)
                .isEqualTo(String.format(CONFIG_ERROR_MESSAGE_TEMPLATE, "deployment-name"));
    }

    @Test
    void responsesUseTheV1Endpoint() {
        useV1EndpointStyle();
        doReturn(Optional.of("resourceName"))
                .when(this.config)
                .resourceName();
        doReturn(Optional.of("deploymentName"))
                .when(this.config)
                .deploymentName();

        assertThat(AzureOpenAiRecorder.responsesBaseUrl(this.config, NamedConfigUtil.DEFAULT_NAME))
                .isEqualTo("https://resourceName.domainName/openai/v1");
    }

    @Test
    void responsesDropATrailingSlashFromAnExplicitEndpoint() {
        useV1EndpointStyle();
        doReturn(Optional.of("https://somewhere.com/openai/v1/"))
                .when(this.config)
                .endpoint();
        doReturn(Optional.of("deploymentName"))
                .when(this.config)
                .deploymentName();

        // the Responses client appends "/responses" to the base URL
        assertThat(AzureOpenAiRecorder.responsesBaseUrl(this.config, NamedConfigUtil.DEFAULT_NAME))
                .isEqualTo("https://somewhere.com/openai/v1");
    }

    @Test
    void responsesRequireTheV1EndpointStyle() {
        doReturn(Optional.of("resourceName"))
                .when(this.config)
                .resourceName();
        doReturn(Optional.of("deploymentName"))
                .when(this.config)
                .deploymentName();

        var configValidationException = catchThrowableOfType(ConfigValidationException.class,
                () -> AzureOpenAiRecorder.responsesBaseUrl(this.config, NamedConfigUtil.DEFAULT_NAME));

        assertThat(configValidationException.getProblemCount()).isEqualTo(1);
        assertThat(configValidationException.getProblem(0))
                .extracting(Problem::getMessage)
                .isEqualTo("quarkus.langchain4j.azure-openai.chat-model.mode=responses requires"
                        + " quarkus.langchain4j.azure-openai.endpoint-style=v1: the Responses API is only available on the"
                        + " v1 endpoints");
    }

    @Test
    void responsesRequireTheV1EndpointStyleForANamedModel() {
        var configValidationException = catchThrowableOfType(ConfigValidationException.class,
                () -> AzureOpenAiRecorder.responsesBaseUrl(this.config, "my-model"));

        assertThat(configValidationException.getProblem(0))
                .extracting(Problem::getMessage)
                .asString()
                .startsWith("quarkus.langchain4j.azure-openai.my-model.chat-model.mode=responses requires"
                        + " quarkus.langchain4j.azure-openai.my-model.endpoint-style=v1");
    }

    @Test
    void responsesSendTheApiKeyInTheAzureHeader() {
        assertThat(AzureOpenAiRecorder.responsesAuthHeaders("my-key", null)).containsExactly(entry("api-key", "my-key"));
    }

    @Test
    void responsesSendTheAdTokenAsABearerToken() {
        assertThat(AzureOpenAiRecorder.responsesAuthHeaders(null, "my-token"))
                .containsExactly(entry("Authorization", "Bearer my-token"));
    }

    @Test
    void responsesSendNoAuthHeaderWhenAnAuthProviderIsUsed() {
        assertThat(AzureOpenAiRecorder.responsesAuthHeaders(null, null)).isEmpty();
    }

    private void useV1EndpointStyle() {
        doReturn(LangChain4jAzureOpenAiConfig.AzureAiConfig.EndpointStyle.V1)
                .when(this.config)
                .endpointStyle();
    }

    static class CustomLangchain4JAzureOpenAiConfig implements LangChain4jAzureOpenAiConfig {

        private final AzureAiConfig azureAiConfig;

        CustomLangchain4JAzureOpenAiConfig(AzureAiConfig azureAiConfig) {
            this.azureAiConfig = azureAiConfig;
        }

        @Override
        public AzureAiConfig defaultConfig() {
            return azureAiConfig;
        }

        @Override
        public Map<String, AzureAiConfig> namedConfig() {
            throw new IllegalStateException("should not be called");
        }
    }

    static class CustomAzureAiConfig implements LangChain4jAzureOpenAiConfig.AzureAiConfig {

        @Override
        public Optional<String> resourceName() {
            return Optional.empty();
        }

        @Override
        public Optional<String> domainName() {
            return Optional.of("domainName");
        }

        @Override
        public Optional<String> deploymentName() {
            return Optional.empty();
        }

        @Override
        public Optional<String> endpoint() {
            return Optional.empty();
        }

        @Override
        public EndpointStyle endpointStyle() {
            return EndpointStyle.DEPLOYMENT;
        }

        @Override
        public Optional<String> adToken() {
            return Optional.empty();
        }

        @Override
        public String apiVersion() {
            return null;
        }

        @Override
        public Optional<String> apiKey() {
            return Optional.of("my-key");
        }

        @Override
        public Optional<Duration> timeout() {
            return Optional.empty();
        }

        @Override
        public Integer maxRetries() {
            return null;
        }

        @Override
        public Optional<Boolean> logRequests() {
            return Optional.empty();
        }

        @Override
        public Optional<Boolean> logResponses() {
            return Optional.empty();
        }

        @Override
        public Optional<Boolean> logRequestsCurl() {
            return Optional.empty();
        }

        @Override
        public Boolean enableIntegration() {
            return null;
        }

        @Override
        public String proxyType() {
            return "HTTP";
        }

        @Override
        public Optional<String> proxyHost() {
            return Optional.empty();
        }

        @Override
        public Integer proxyPort() {
            return 0;
        }

        @Override
        public ChatModelConfig chatModel() {
            return new ChatModelConfig() {
                @Override
                public Mode mode() {
                    return Mode.CHAT_COMPLETION;
                }

                @Override
                public ResponsesChatModelConfig responses() {
                    return null;
                }

                @Override
                public Optional<String> resourceName() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> domainName() {
                    return Optional.of("domainName");
                }

                @Override
                public Optional<String> deploymentName() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> endpoint() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> adToken() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> apiVersion() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> apiKey() {
                    return Optional.empty();
                }

                @Override
                public Optional<Double> temperature() {
                    return Optional.empty();
                }

                @Override
                public Optional<Double> topP() {
                    return Optional.empty();
                }

                @Override
                public Optional<Integer> seed() {
                    return Optional.empty();
                }

                @Override
                public Optional<Integer> maxTokens() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> reasoningEffort() {
                    return Optional.empty();
                }

                @Override
                public Double presencePenalty() {
                    return null;
                }

                @Override
                public Double frequencyPenalty() {
                    return null;
                }

                @Override
                public Optional<Integer> maxCompletionTokens() {
                    return Optional.empty();
                }

                @Override
                public Optional<List<String>> stop() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> responseFormat() {
                    return Optional.empty();
                }

                @Override
                public Optional<Boolean> logRequests() {
                    return Optional.empty();
                }

                @Override
                public Optional<Boolean> logResponses() {
                    return Optional.empty();
                }

            };
        }

        @Override
        public EmbeddingModelConfig embeddingModel() {
            return new EmbeddingModelConfig() {
                @Override
                public Optional<String> resourceName() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> domainName() {
                    return Optional.of("domainName");
                }

                @Override
                public Optional<String> deploymentName() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> endpoint() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> adToken() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> apiVersion() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> apiKey() {
                    return Optional.empty();
                }

                @Override
                public Optional<Boolean> logRequests() {
                    return Optional.empty();
                }

                @Override
                public Optional<Boolean> logResponses() {
                    return Optional.empty();
                }

            };
        }

        @Override
        public ImageModelConfig imageModel() {
            return new ImageModelConfig() {
                @Override
                public Optional<String> resourceName() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> domainName() {
                    return Optional.of("domainName");
                }

                @Override
                public Optional<String> deploymentName() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> endpoint() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> adToken() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> apiVersion() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> apiKey() {
                    return Optional.empty();
                }

                @Override
                public String modelName() {
                    return null;
                }

                @Override
                public Optional<Boolean> persist() {
                    return Optional.empty();
                }

                @Override
                public Optional<Path> persistDirectory() {
                    return Optional.empty();
                }

                @Override
                public String size() {
                    return null;
                }

                @Override
                public Optional<String> quality() {
                    return Optional.empty();
                }

                @Override
                public int number() {
                    return 0;
                }

                @Override
                public Optional<String> user() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> outputFormat() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> background() {
                    return Optional.empty();
                }

                @Override
                public Optional<Integer> outputCompression() {
                    return Optional.empty();
                }

                @Override
                public Optional<Boolean> logRequests() {
                    return Optional.empty();
                }

                @Override
                public Optional<Boolean> logResponses() {
                    return Optional.empty();
                }
            };
        }

        @Override
        public AudioTranscriptionModelConfig audioTranscriptionModel() {
            return new AudioTranscriptionModelConfig() {
                @Override
                public Optional<String> resourceName() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> domainName() {
                    return Optional.of("domainName");
                }

                @Override
                public Optional<String> deploymentName() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> endpoint() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> adToken() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> apiVersion() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> apiKey() {
                    return Optional.empty();
                }

                @Override
                public String modelName() {
                    return null;
                }

                @Override
                public Optional<Boolean> logRequests() {
                    return Optional.empty();
                }

                @Override
                public Optional<Boolean> logResponses() {
                    return Optional.empty();
                }
            };
        }
    }
}
