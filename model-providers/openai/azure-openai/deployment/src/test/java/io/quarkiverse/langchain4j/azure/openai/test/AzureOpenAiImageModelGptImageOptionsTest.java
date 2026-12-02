package io.quarkiverse.langchain4j.azure.openai.test;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.data.image.Image;
import dev.langchain4j.model.image.ImageModel;
import io.quarkiverse.langchain4j.ModelName;
import io.quarkiverse.langchain4j.mockapi.CapturedRequest;
import io.quarkiverse.langchain4j.mockapi.MockModelServer;
import io.quarkus.test.QuarkusExtensionTest;
import tools.jackson.databind.JsonNode;

/**
 * The GPT Image options with a combination the Azure deployment API supports: {@code jpeg} with a compression level,
 * on {@code api-version} {@code 2025-04-01-preview}. GPT Image replies with base64-encoded images.
 */
public class AzureOpenAiImageModelGptImageOptionsTest {

    private static final String API_VERSION = "2025-04-01-preview";

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.api-key", "whatever")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.image-model.api-version", API_VERSION)
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.image-model.output-format", "jpeg")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.image-model.output-compression", "80")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.image-model.background", "opaque")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.other.api-key", "whatever");

    @Inject
    ImageModel imageModel;

    @Inject
    @ModelName("other")
    ImageModel otherImageModel;

    @Inject
    MockModelServer mock;

    @BeforeEach
    void reset() {
        mock.reset();
        mock.raw().on("POST", "/openai/deployments/*/images/generations")
                .reply(200, "{\"created\":0,\"data\":[{\"b64_json\":\"aW1hZ2U=\"}]}");
    }

    @Test
    void configuredOptionsAreSent() {
        Image image = imageModel.generate("cat").content();

        assertThat(image.base64Data()).isEqualTo("aW1hZ2U=");
        assertThat(mock.requests()).hasSize(1);
        CapturedRequest request = mock.requests().get(0);
        assertThat(request.query()).contains("api-version=" + API_VERSION);
        JsonNode body = request.bodyAsJson();
        assertThat(body.get("output_format").asString()).isEqualTo("jpeg");
        assertThat(body.get("output_compression").asInt()).isEqualTo(80);
        assertThat(body.get("background").asString()).isEqualTo("opaque");
        assertThat(body.has("quality")).isFalse();
    }

    @Test
    void optionsAreOmittedWhenNotConfigured() {
        otherImageModel.generate("cat");

        assertThat(mock.requests()).hasSize(1);
        JsonNode body = mock.requests().get(0).bodyAsJson();
        assertThat(body.has("output_format")).isFalse();
        assertThat(body.has("background")).isFalse();
        assertThat(body.has("output_compression")).isFalse();
        assertThat(body.has("quality")).isFalse();
    }
}
