package io.quarkiverse.langchain4j.cohere.runtime;

import java.time.Duration;
import java.util.List;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.cohere.CohereScoringModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.scoring.ScoringModel;
import io.quarkiverse.langchain4j.jaxrsclient.JaxRsHttpClientBuilder;

public class QuarkusCohereScoringModel implements ScoringModel {

    private final CohereScoringModel delegate;

    public QuarkusCohereScoringModel(
            String baseUrl,
            String apiKey,
            String model,
            Duration timeout,
            Integer maxRetries) {
        if (maxRetries < 1) {
            throw new IllegalArgumentException("max-retries must be at least 1");
        }
        this.delegate = CohereScoringModel.builder()
                .httpClientBuilder(new JaxRsHttpClientBuilder())
                // LangChain4j appends the name of the operation to the base URL, and this model uses the v2 API
                .baseUrl(baseUrl.endsWith("/") ? baseUrl + "v2/" : baseUrl + "/v2/")
                .apiKey(apiKey)
                .modelName(model)
                .timeout(timeout)
                .maxRetries(maxRetries)
                .build();
    }

    @Override
    public Response<List<Double>> scoreAll(List<TextSegment> segments, String query) {
        return delegate.scoreAll(segments, query);
    }
}
