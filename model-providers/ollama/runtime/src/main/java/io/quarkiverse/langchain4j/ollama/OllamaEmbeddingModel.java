package io.quarkiverse.langchain4j.ollama;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.spi.CDI;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.output.TokenUsage;
import io.quarkiverse.langchain4j.auth.ModelAuthProvider;
import io.quarkiverse.langchain4j.jaxrsclient.JaxRsHttpClientBuilder;
import io.quarkus.tls.TlsConfiguration;
import io.quarkus.tls.TlsConfigurationRegistry;

public class OllamaEmbeddingModel implements EmbeddingModel {

    /**
     * How many segments go into one {@code /api/embed} request unless configured otherwise. Ollama documents no
     * limit on the {@code input} array, but an unbounded request grows with the corpus being ingested and can
     * exceed what a reverse proxy in front of Ollama accepts, so the batch is capped like other providers do.
     */
    public static final int DEFAULT_MAX_SEGMENTS_PER_BATCH = 100;

    // the LangChain4j model has the same simple name as this class
    private final dev.langchain4j.model.ollama.OllamaEmbeddingModel delegate;
    private final int maxSegmentsPerBatch;

    private OllamaEmbeddingModel(Builder builder) {
        JaxRsHttpClientBuilder httpClientBuilder = new JaxRsHttpClientBuilder();
        configureAuthAndTls(httpClientBuilder, builder.configName, builder.tlsConfigurationName);
        delegate = dev.langchain4j.model.ollama.OllamaEmbeddingModel.builder()
                .httpClientBuilder(httpClientBuilder)
                .baseUrl(builder.baseUrl)
                .timeout(builder.timeout)
                .modelName(builder.model)
                // a request is sent once: the LangChain4j model would retry it twice by default
                .maxRetries(0)
                .logRequests(builder.logRequests)
                .logResponses(builder.logResponses)
                .build();
        if (builder.maxSegmentsPerBatch < 1) {
            throw new IllegalArgumentException("maxSegmentsPerBatch must be at least 1");
        }
        maxSegmentsPerBatch = builder.maxSegmentsPerBatch;
    }

    private static void configureAuthAndTls(JaxRsHttpClientBuilder httpClientBuilder, String configName,
            String tlsConfigurationName) {
        Optional<ModelAuthProvider> maybeModelAuthProvider = ModelAuthProvider.resolve(configName);
        if (maybeModelAuthProvider.isPresent()) {
            httpClientBuilder.addClientProvider(new OllamaModelAuthProviderFilter(maybeModelAuthProvider.get()));
        }

        Instance<TlsConfigurationRegistry> tlsConfigurationRegistry = CDI.current().select(TlsConfigurationRegistry.class);
        if (tlsConfigurationRegistry.isResolvable()) {
            Optional<TlsConfiguration> maybeTlsConfiguration = TlsConfiguration.from(tlsConfigurationRegistry.get(),
                    Optional.ofNullable(tlsConfigurationName));
            if (maybeTlsConfiguration.isPresent()) {
                httpClientBuilder.tlsConfiguration(maybeTlsConfiguration.get());
            }
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * Embeds the segments in batches of at most {@code maxSegmentsPerBatch} per {@code /api/embed} call: the endpoint
     * accepts an array of inputs and returns one vector per input, in input order. Each batch is one call to the
     * LangChain4j Ollama embedding model, which sends all the segments it is given in one request.
     */
    @Override
    public Response<List<Embedding>> embedAll(List<TextSegment> textSegments) {
        List<Embedding> embeddings = new ArrayList<>(textSegments.size());
        TokenUsage tokenUsage = null;
        for (int from = 0; from < textSegments.size(); from += maxSegmentsPerBatch) {
            List<TextSegment> batch = textSegments.subList(from, Math.min(from + maxSegmentsPerBatch, textSegments.size()));

            Response<List<Embedding>> response = delegate.embedAll(batch);

            embeddings.addAll(response.content());
            if (response.tokenUsage() != null) {
                tokenUsage = TokenUsage.sum(tokenUsage, response.tokenUsage());
            }
        }

        return Response.from(embeddings, tokenUsage);
    }

    public static final class Builder {
        private String baseUrl = "http://localhost:11434";
        private String tlsConfigurationName;
        private Duration timeout = Duration.ofSeconds(10);
        private String model;
        private int maxSegmentsPerBatch = DEFAULT_MAX_SEGMENTS_PER_BATCH;

        private boolean logRequests = false;
        private boolean logResponses = false;
        private String configName;

        private Builder() {
        }

        public Builder baseUrl(String val) {
            baseUrl = val;
            return this;
        }

        public Builder tlsConfigurationName(String tlsConfigurationName) {
            this.tlsConfigurationName = tlsConfigurationName;
            return this;
        }

        public Builder timeout(Duration val) {
            this.timeout = val;
            return this;
        }

        public Builder model(String val) {
            model = val;
            return this;
        }

        /**
         * The maximum number of segments sent in one {@code /api/embed} request; larger inputs to
         * {@link #embedAll(List)} are split into consecutive requests.
         */
        public Builder maxSegmentsPerBatch(int maxSegmentsPerBatch) {
            this.maxSegmentsPerBatch = maxSegmentsPerBatch;
            return this;
        }

        public Builder logRequests(boolean logRequests) {
            this.logRequests = logRequests;
            return this;
        }

        public Builder logResponses(boolean logResponses) {
            this.logResponses = logResponses;
            return this;
        }

        public Builder configName(String configName) {
            this.configName = configName;
            return this;
        }

        public OllamaEmbeddingModel build() {
            return new OllamaEmbeddingModel(this);
        }
    }

}
