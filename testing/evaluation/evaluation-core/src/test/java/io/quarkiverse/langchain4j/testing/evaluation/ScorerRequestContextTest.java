package io.quarkiverse.langchain4j.testing.evaluation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import jakarta.inject.Inject;

import org.junit.jupiter.api.Test;

import io.quarkus.test.junit.QuarkusTest;

@QuarkusTest
class ScorerRequestContextTest {

    @Inject
    RequestScopedCounter counter;
    static final int SAMPLES_NUMBER = 4;

    @SuppressWarnings("unchecked")
    @Test
    void functionAndStrategiesCanCallRequestScopedBeans() {
        try (Scorer scorer = new Scorer(2)) {
            EvaluationReport<Integer> report = scorer.evaluate(samples(), new Function<Parameters, Integer>() {
                @Override
                public Integer apply(Parameters parameters) {
                    return counter.increment();
                }
            }, new EvaluationStrategy<Integer>() {
                @Override
                public EvaluationResult evaluate(EvaluationSample<Integer> sample, Integer output) {
                    // The strategy runs in the same request context as the function it evaluates.
                    return EvaluationResult.fromBoolean(counter.increment() == output + 1);
                }
            });

            assertThat(report.evaluations()).hasSize(SAMPLES_NUMBER);
            for (Scorer.EvaluationResult<Integer> evaluation : report.evaluations()) {
                assertThat(evaluation.thrown()).isNull();
                assertThat(evaluation.passed()).isTrue();
            }
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void eachExecutionGetsItsOwnRequestContext() {
        try (Scorer scorer = new Scorer(2, 3)) {
            EvaluationReport<Integer> report = scorer.evaluate(samples(), new Function<Parameters, Integer>() {
                @Override
                public Integer apply(Parameters parameters) {
                    counter.increment();
                    return counter.increment();
                }
            }, new EvaluationStrategy<Integer>() {
                @Override
                public EvaluationResult evaluate(EvaluationSample<Integer> sample, Integer output) {
                    return EvaluationResult.fromBoolean(true);
                }
            });

            // If executions shared a request context, the counter would keep growing across samples and trials.
            assertThat(report.evaluations()).hasSize(12);
            for (Scorer.EvaluationResult<Integer> evaluation : report.evaluations()) {
                assertThat(evaluation.thrown()).isNull();
                assertThat(evaluation.result()).isEqualTo(2);
            }
        }
    }

    private static Samples<Integer> samples() {
        List<EvaluationSample<Integer>> samples = new ArrayList<>();
        for (int i = 0; i < SAMPLES_NUMBER; i++) {
            samples.add(new EvaluationSample<>("sample-" + i, new Parameters(), 0, List.of()));
        }
        return new Samples<>(samples);
    }
}
