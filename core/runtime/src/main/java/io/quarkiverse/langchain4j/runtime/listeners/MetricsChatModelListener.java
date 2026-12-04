package io.quarkiverse.langchain4j.runtime.listeners;

import java.util.Locale;
import java.util.concurrent.TimeUnit;

import org.jboss.logging.Logger;

import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import io.micrometer.core.instrument.Clock;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import io.quarkiverse.langchain4j.cost.CacheTokenUsage;
import io.quarkiverse.langchain4j.cost.CacheTokenUsageResolver;
import io.quarkiverse.langchain4j.cost.Cost;
import io.quarkiverse.langchain4j.cost.CostEstimatorService;
import io.quarkiverse.langchain4j.runtime.ContextLocals;
import io.quarkiverse.langchain4j.runtime.aiservice.AiServiceConstants;

/**
 * Creates metrics that follow the
 * <a href="https://github.com/open-telemetry/semantic-conventions/blob/main/docs/gen-ai/gen-ai-spans.md">Semantic Conventions
 * for GenAI Metrics</a>
 */
public class MetricsChatModelListener implements ChatModelListener {

    private static final Logger log = Logger.getLogger(MetricsChatModelListener.class);

    public static final String START_TIME_KEY_NAME = "startTime";

    private final CostEstimatorService costEstimatorService;
    private final CacheTokenUsageResolver cacheTokenUsageResolver;

    /**
     * @deprecated This legacy counter will be removed in a future release in favor of
     *             {@code gen_ai.client.token.usage.distribution}.
     */
    @Deprecated(forRemoval = true)
    private final Meter.MeterProvider<Counter> inputTokenUsage;
    /**
     * @deprecated This legacy counter will be removed in a future release in favor of
     *             {@code gen_ai.client.token.usage.distribution}.
     */
    @Deprecated(forRemoval = true)
    private final Meter.MeterProvider<Counter> outputTokenUsage;
    /**
     * @deprecated This legacy counter will be removed in a future release in favor of
     *             {@code gen_ai.client.token.usage.distribution}.
     */
    @Deprecated(forRemoval = true)
    private final Meter.MeterProvider<Counter> cacheReadInputTokenUsage;
    /**
     * @deprecated This legacy counter will be removed in a future release in favor of
     *             {@code gen_ai.client.token.usage.distribution}.
     */
    @Deprecated(forRemoval = true)
    private final Meter.MeterProvider<Counter> cacheCreationInputTokenUsage;
    private final Meter.MeterProvider<DistributionSummary> tokenUsageDistribution;
    private final Meter.MeterProvider<Timer> duration;
    private final Meter.MeterProvider<Timer> timeToFirstChunk;
    private final Meter.MeterProvider<Counter> estimatedCost;

    public MetricsChatModelListener(CostEstimatorService costEstimatorService,
            CacheTokenUsageResolver cacheTokenUsageResolver) {
        this.costEstimatorService = costEstimatorService;
        this.cacheTokenUsageResolver = cacheTokenUsageResolver;

        this.inputTokenUsage = Counter.builder("gen_ai.client.token.usage")
                .description("Measures number of input tokens used")
                .tag("gen_ai.operation.name", "chat")
                .tag("gen_ai.token.type", "input")
                .withRegistry(Metrics.globalRegistry);
        this.outputTokenUsage = Counter.builder("gen_ai.client.token.usage")
                .description("Measures number of output tokens used")
                .tag("gen_ai.operation.name", "chat")
                .tag("gen_ai.token.type", "output")
                .withRegistry(Metrics.globalRegistry);
        this.cacheReadInputTokenUsage = Counter.builder("gen_ai.client.token.usage")
                .description("Measures number of input tokens read from the prompt cache")
                .tag("gen_ai.operation.name", "chat")
                .tag("gen_ai.token.type", "cache_read")
                .withRegistry(Metrics.globalRegistry);
        this.cacheCreationInputTokenUsage = Counter.builder("gen_ai.client.token.usage")
                .description("Measures number of input tokens written to the prompt cache")
                .tag("gen_ai.operation.name", "chat")
                .tag("gen_ai.token.type", "cache_creation")
                .withRegistry(Metrics.globalRegistry);
        this.tokenUsageDistribution = DistributionSummary.builder("gen_ai.client.token.usage.distribution")
                .description("Distribution of token usage per request")
                .tag("gen_ai.operation.name", "chat")
                .withRegistry(Metrics.globalRegistry);
        this.duration = Timer.builder("gen_ai.client.operation.duration")
                .description("GenAI operation duration")
                .tag("gen_ai.operation.name", "chat")
                .withRegistry(Metrics.globalRegistry);
        this.timeToFirstChunk = Timer.builder("gen_ai.client.inference.time_to_first_chunk")
                .description("Time to the first chunk of a streamed response")
                .tag("gen_ai.operation.name", "chat")
                .withRegistry(Metrics.globalRegistry);
        this.estimatedCost = Counter.builder("gen_ai.client.estimated_cost")
                .description("Estimated cost of the request")
                .tag("gen_ai.operation.name", "chat")
                .tag("gen_ai.token.type", "output")
                .withRegistry(Metrics.globalRegistry);
    }

    @Override
    public void onRequest(ChatModelRequestContext requestContext) {
        final long startTime = Clock.SYSTEM.monotonicTime();
        requestContext.attributes().put(START_TIME_KEY_NAME, startTime);
        if (!FirstChunkNotifier.isObserving(requestContext)) {
            return;
        }
        // the tags are built now, as the AI service context is not available on the thread delivering the chunk
        Tags tags = buildTags(requestContext.chatRequest(), "none", requestContext.modelProvider(), "none");
        FirstChunkNotifier.onFirstChunk(requestContext, new Runnable() {
            @Override
            public void run() {
                timeToFirstChunk.withTags(tags).record(Clock.SYSTEM.monotonicTime() - startTime, TimeUnit.NANOSECONDS);
            }
        });
    }

    @Override
    public void onResponse(ChatModelResponseContext responseContext) {
        final long endTime = Clock.SYSTEM.monotonicTime();

        ChatResponse response = responseContext.chatResponse();
        String responseModel = response.metadata().modelName() != null
                ? response.metadata().modelName()
                : "none";

        Tags tags = buildTags(responseContext.chatRequest(), responseModel, responseContext.modelProvider(), "none");

        recordTokenUsage(responseContext, tags);
        recordDuration(responseContext, endTime, tags);
    }

    @Override
    public void onError(ChatModelErrorContext errorContext) {
        final long endTime = Clock.SYSTEM.monotonicTime();

        Long startTime = (Long) errorContext.attributes().get(START_TIME_KEY_NAME);
        if (startTime == null) {
            // should never happen
            log.warn("No start time found in response");
            return;
        }

        // The OpenTelemetry semantic conventions define error.type as a low-cardinality attribute
        // (the exception class name), never the exception message, which may embed request-scoped values
        // such as request ids or token counts.
        String errorType = errorContext.error() != null
                ? errorContext.error().getClass().getName()
                : "none";

        // The tag keys must match the ones used in onResponse: registries such as Prometheus reject
        // meters with the same name but a different set of tag keys.
        Tags tags = buildTags(errorContext.chatRequest(), "none", errorContext.modelProvider(), errorType);

        duration.withTags(tags).record(endTime - startTime, TimeUnit.NANOSECONDS);
    }

    /**
     * Builds the tag set shared by every meter recorded by this listener. Both the success and the error path must
     * go through this method so that they always register the same tag keys.
     */
    private static Tags buildTags(ChatRequest request, String responseModel, ModelProvider modelProvider,
            String errorType) {
        String requestModel = request != null
                && request.parameters() != null
                && request.parameters().modelName() != null
                        ? request.parameters().modelName()
                        : "none";
        String providerName = modelProvider != null
                ? modelProvider.toString().toLowerCase(Locale.ROOT)
                : "none";

        String aiServiceClassName = "none";
        String aiServiceMethodName = "none";
        if (ContextLocals.duplicatedContextActive()) {
            String cls = ContextLocals.get(AiServiceConstants.AI_SERVICE_CLASS_NAME);
            if (cls != null) {
                aiServiceClassName = cls;
            }
            String mtd = ContextLocals.get(AiServiceConstants.AI_SERVICE_METHODNAME);
            if (mtd != null) {
                aiServiceMethodName = mtd;
            }
        }

        return Tags.of("gen_ai.request.model", requestModel)
                .and("gen_ai.response.model", responseModel)
                .and("gen_ai.provider.name", providerName)
                .and("ai_service.class_name", aiServiceClassName)
                .and("ai_service.method_name", aiServiceMethodName)
                .and("error.type", errorType);
    }

    private void recordTokenUsage(ChatModelResponseContext responseContext, Tags tags) {
        TokenUsage tokenUsage = responseContext.chatResponse().tokenUsage();
        if (tokenUsage == null) {
            return;
        }

        Integer inputTokenCount = tokenUsage.inputTokenCount();
        if (inputTokenCount != null) {
            inputTokenUsage
                    .withTags(tags)
                    .increment(inputTokenCount);
            recordTokenUsageDistribution(tags, "input", inputTokenCount);
        }
        Integer outputTokenCount = tokenUsage.outputTokenCount();
        if (outputTokenCount != null) {
            outputTokenUsage
                    .withTags(tags)
                    .increment(outputTokenCount);
            recordTokenUsageDistribution(tags, "output", outputTokenCount);
        }
        CacheTokenUsage cacheTokenUsage = cacheTokenUsageResolver.resolve(tokenUsage);
        Integer cacheReadInputTokens = cacheTokenUsage.cacheReadInputTokens();
        if (cacheReadInputTokens != null && cacheReadInputTokens > 0) {
            cacheReadInputTokenUsage
                    .withTags(tags)
                    .increment(cacheReadInputTokens);
            recordTokenUsageDistribution(tags, "cache_read", cacheReadInputTokens);
        }
        Integer cacheCreationInputTokens = cacheTokenUsage.cacheCreationInputTokens();
        if (cacheCreationInputTokens != null && cacheCreationInputTokens > 0) {
            cacheCreationInputTokenUsage
                    .withTags(tags)
                    .increment(cacheCreationInputTokens);
            recordTokenUsageDistribution(tags, "cache_creation", cacheCreationInputTokens);
        }
        if (inputTokenCount != null && outputTokenCount != null) {
            Cost costEstimate = costEstimatorService.estimate(responseContext);
            if (costEstimate != null) {
                estimatedCost.withTags(tags.and("currency", costEstimate.currencyCode()))
                        .increment(costEstimate.number().doubleValue());
            }
        }
    }

    private void recordTokenUsageDistribution(Tags tags, String tokenType, int tokenCount) {
        tokenUsageDistribution
                .withTags(tags.and("gen_ai.token.type", tokenType))
                .record(tokenCount);
    }

    private void recordDuration(ChatModelResponseContext responseContext, long endTime, Tags tags) {
        Long startTime = (Long) responseContext.attributes().get(START_TIME_KEY_NAME);
        if (startTime == null) {
            // should never happen
            log.warn("No start time found in response");
            return;
        }
        duration.withTags(tags).record(endTime - startTime, TimeUnit.NANOSECONDS);
    }
}
