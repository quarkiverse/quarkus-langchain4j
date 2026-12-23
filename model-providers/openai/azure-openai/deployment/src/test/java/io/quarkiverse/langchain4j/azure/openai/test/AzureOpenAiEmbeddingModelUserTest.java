package io.quarkiverse.langchain4j.azure.openai.test;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.IntStream;

import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.request.EmbeddingRequest;
import dev.langchain4j.model.openai.OpenAiEmbeddingRequestParameters;
import io.quarkiverse.langchain4j.mockapi.EmbeddingReply;
import io.quarkiverse.langchain4j.mockapi.MockModelServer;
import io.quarkus.test.QuarkusExtensionTest;

public class AzureOpenAiEmbeddingModelUserTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.api-key", "whatever")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.embedding-model.user", "user-1234");

    @Inject
    EmbeddingModel embeddingModel;

    @Inject
    MockModelServer mock;

    @BeforeEach
    void reset() {
        mock.reset();
        mock.embeddings().reply(EmbeddingReply.of(new float[] { 0.1f, 0.2f }));
    }

    @Test
    void configuredUserIsSent() {
        embeddingModel.embed("hello");

        assertThat(mock.embeddings().singleRequest().bodyAsJson().get("user").asString()).isEqualTo("user-1234");
    }

    @Test
    void requestUserOverridesConfiguredUserInEveryBatch() {
        // replace the single-vector reply queued by reset(), which doesn't match a batch of 16 inputs
        mock.reset();
        mock.embeddings().defaultReply(EmbeddingReply.derived(2));
        // 17 inputs are sent in two batches, as Azure accepts at most 16 inputs per request
        String[] texts = IntStream.range(0, 17).mapToObj(i -> "text " + i).toArray(String[]::new);

        embeddingModel.embed(EmbeddingRequest.builder()
                .inputs(texts)
                .parameters(OpenAiEmbeddingRequestParameters.builder().user("caller-42").build())
                .build());

        assertThat(mock.embeddings().requests())
                .hasSize(2)
                .allSatisfy(request -> assertThat(request.bodyAsJson().get("user").asString()).isEqualTo("caller-42"));
    }
}
