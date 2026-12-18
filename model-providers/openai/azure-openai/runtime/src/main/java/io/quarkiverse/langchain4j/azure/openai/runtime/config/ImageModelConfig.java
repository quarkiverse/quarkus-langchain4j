package io.quarkiverse.langchain4j.azure.openai.runtime.config;

import java.nio.file.Path;
import java.util.Optional;

import io.quarkus.runtime.annotations.ConfigDocDefault;
import io.quarkus.runtime.annotations.ConfigGroup;
import io.smallrye.config.WithDefault;

@ConfigGroup
public interface ImageModelConfig {
    /**
     * This property will override the {@code quarkus.langchain4j.azure-openai.resource-name}
     * specifically for image models if it is set.
     */
    Optional<String> resourceName();

    /**
     * This property will override the {@code quarkus.langchain4j.azure-openai.domain-name}
     * specifically for image models if it is set.
     */
    Optional<String> domainName();

    /**
     * This property will override the {@code quarkus.langchain4j.azure-openai.deployment-name}
     * specifically for image models if it is set.
     */
    Optional<String> deploymentName();

    /**
     * This property will override the {@code quarkus.langchain4j.azure-openai.endpoint}
     * specifically for image models if it is set.
     */
    Optional<String> endpoint();

    /**
     * The Azure AD token to use for this operation.
     * If present, then the requests towards OpenAI will include this in the Authorization header.
     * Note that this property overrides the functionality of {@code quarkus.langchain4j.azure-openai.embedding-model.api-key}.
     */
    Optional<String> adToken();

    /**
     * The API version to use for this operation. This follows the YYYY-MM-DD format
     */
    Optional<String> apiVersion();

    /**
     * Azure OpenAI API key
     */
    Optional<String> apiKey();

    /**
     * Model name to use
     */
    @WithDefault("dall-e-3")
    String modelName();

    /**
     * Configure whether the generated images will be saved to disk.
     * By default, persisting is disabled, but it is implicitly enabled when
     * {@code quarkus.langchain4j.openai.image-mode.directory} is set and this property is not to {@code false}
     */
    @ConfigDocDefault("false")
    Optional<Boolean> persist();

    /**
     * The path where the generated images will be persisted to disk.
     * This only applies of {@code quarkus.langchain4j.openai.image-mode.persist} is not set to {@code false}.
     */
    @ConfigDocDefault("${java.io.tmpdir}/dall-e-images")
    Optional<Path> persistDirectory();

    /**
     * The size of the generated images.
     * <p>
     * Must be one of {@code 1024x1024}, {@code 1792x1024}, or {@code 1024x1792} when the model is {@code dall-e-3}.
     * <p>
     * Must be one of {@code 256x256}, {@code 512x512}, or {@code 1024x1024} when the model is {@code dall-e-2}.
     */
    @WithDefault("1024x1024")
    String size();

    /**
     * The quality of the image that will be generated.
     * <p>
     * {@code gpt-image-1} series deployments accept {@code low}, {@code medium}, {@code high} and {@code auto};
     * {@code dall-e-3} deployments accept {@code standard} and {@code hd}. When it is not set, the request has no
     * {@code quality} and the deployment uses its own default.
     */
    Optional<String> quality();

    /**
     * The number of images to generate.
     * <p>
     * Must be between 1 and 10.
     * <p>
     * When the model is dall-e-3, only n=1 is supported.
     */
    @WithDefault("1")
    int number();

    /**
     * A unique identifier representing your end-user, which can help OpenAI to monitor and detect abuse.
     */
    Optional<String> user();

    /**
     * The output format of the generated image: {@code png} (the service default) or {@code jpeg}.
     * <p>
     * Only supported by {@code gpt-image-1} series deployments, with {@code api-version} {@code 2025-04-01-preview} or
     * later. Azure OpenAI doesn't support {@code webp}.
     */
    Optional<String> outputFormat();

    /**
     * The background of the generated image: {@code transparent}, {@code opaque} or {@code auto} (the service default).
     * <p>
     * Only supported by {@code gpt-image-1} series deployments, with {@code api-version} {@code 2025-04-01-preview} or
     * later. A transparent background requires the {@code png} output format.
     */
    Optional<String> background();

    /**
     * The compression level of the generated image, from 0 to 100 (the service default is 100).
     * <p>
     * Only supported by {@code gpt-image-1} series deployments with the {@code jpeg} output format, with
     * {@code api-version} {@code 2025-04-01-preview} or later.
     */
    Optional<Integer> outputCompression();

    /**
     * Whether image model requests should be logged
     */
    @ConfigDocDefault("false")
    Optional<Boolean> logRequests();

    /**
     * Whether image model responses should be logged
     */
    @ConfigDocDefault("false")
    Optional<Boolean> logResponses();
}
