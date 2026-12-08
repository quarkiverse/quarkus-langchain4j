package io.quarkiverse.langchain4j.testing.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ScorerTest {

    private Scorer scorer;

    @AfterEach
    void tearDown() {
        if (scorer != null) {
            scorer.close();
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void throwingAdvisoryStrategyShouldNotBlock() {
        scorer = new Scorer(1);
        EvaluationSample<String> sample = new EvaluationSample<>("Sample", new Parameters(), "expected", List.of());
        EvaluationStrategy<String> judge = (s, actual) -> {
            throw new IllegalStateException("judge timed out");
        };
        EvaluationStrategy<String> exact = (s, actual) -> EvaluationResult.fromBoolean(true);

        EvaluationReport<String> report = scorer.evaluate(new Samples<>(sample), params -> "expected",
                EvaluationStrategy.toAdvisory(judge), exact);

        assertThat(report.evaluations()).hasSize(2);
        Scorer.EvaluationResult<String> judgeResult = report.evaluations().get(0);
        assertThat(judgeResult.advisory()).isTrue();
        assertThat(judgeResult.passed()).isFalse();
        assertThat(judgeResult.result()).isEqualTo("expected");
        assertThat(judgeResult.thrown()).isInstanceOf(IllegalStateException.class);
        assertThat(report.evaluations().get(1).passed()).isTrue();
        assertThat(report.score()).isEqualTo(100.0);
    }

    static class JudgeStrategy implements EvaluationStrategy<String> {
        @Override
        public EvaluationResult evaluate(EvaluationSample<String> sample, String output) {
            return EvaluationResult.fromBoolean(true);
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void reportListsStrategyNamesInOrder() {
        EvaluationSample<String> sample = new EvaluationSample<>("Sample", new Parameters(), "expected", List.of());

        EvaluationReport<String> report = new Scorer().evaluate(new Samples<>(sample), params -> "expected",
                new JudgeStrategy(), EvaluationStrategy.toAdvisory(new JudgeStrategy()));

        assertThat(report.strategies()).containsExactly("JudgeStrategy", "JudgeStrategy (advisory)");
    }

    @SuppressWarnings("unchecked")
    @Test
    void lambdaStrategiesHaveStableNames() {
        EvaluationSample<String> sample = new EvaluationSample<>("Sample", new Parameters(), "expected", List.of());
        EvaluationStrategy<String> lambda = (s, output) -> EvaluationResult.fromBoolean(true);

        EvaluationReport<String> report = new Scorer().evaluate(new Samples<>(sample), params -> "expected",
                lambda, EvaluationStrategy.toAdvisory(lambda));

        assertThat(report.strategies()).containsExactly("lambda", "lambda (advisory)");
    }

    // what Quarkus generates for a CDI bean injected into a test, and for an intercepted bean
    static class Judge_ClientProxy extends JudgeStrategy {
    }

    static class Judge_Subclass extends JudgeStrategy {
    }

    @SuppressWarnings("unchecked")
    @Test
    void cdiBeansAreNamedAfterTheirBeanClass() {
        EvaluationSample<String> sample = new EvaluationSample<>("Sample", new Parameters(), "expected", List.of());

        EvaluationReport<String> report = new Scorer().evaluate(new Samples<>(sample), params -> "expected",
                new Judge_ClientProxy(), EvaluationStrategy.toAdvisory(new Judge_Subclass()));

        assertThat(report.strategies()).containsExactly("Judge", "Judge (advisory)");
    }

    static class NamedStrategy extends JudgeStrategy {
        @Override
        public String name() {
            return "exact-match";
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void strategiesCanNameThemselves() {
        EvaluationSample<String> sample = new EvaluationSample<>("Sample", new Parameters(), "expected", List.of());
        EvaluationStrategy<String> named = new NamedStrategy();

        EvaluationReport<String> report = new Scorer().evaluate(new Samples<>(sample), params -> "expected",
                named, EvaluationStrategy.toAdvisory(named));

        assertThat(report.strategies()).containsExactly("exact-match", "exact-match (advisory)");
        assertThat(report.evaluations()).extracting(Scorer.EvaluationResult::strategy)
                .containsExactly("exact-match", "exact-match (advisory)");
    }

    @SuppressWarnings("unchecked")
    @Test
    void anonymousStrategiesHaveStableNames() {
        EvaluationSample<String> sample = new EvaluationSample<>("Sample", new Parameters(), "expected", List.of());
        EvaluationStrategy<String> anonymous = new EvaluationStrategy<>() {
            @Override
            public EvaluationResult evaluate(EvaluationSample<String> s, String output) {
                return EvaluationResult.fromBoolean(true);
            }
        };

        EvaluationReport<String> report = new Scorer().evaluate(new Samples<>(sample), params -> "expected",
                anonymous, EvaluationStrategy.toAdvisory(anonymous));

        assertThat(report.strategies()).containsExactly("ScorerTest$1", "ScorerTest$1 (advisory)");
    }

    @SuppressWarnings("unchecked")
    @Test
    void advisoryStrategyShouldBeLoggedWithTheNameOfTheWrappedStrategy() {
        scorer = new Scorer(1);
        EvaluationSample<String> sample = new EvaluationSample<>("Sample", new Parameters(), "expected", List.of());
        List<String> messages = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.logging.Logger logger = java.util.logging.Logger.getLogger(Scorer.class.getName());
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord record) {
                messages.add(new java.util.logging.SimpleFormatter().formatMessage(record));
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };

        logger.addHandler(handler);
        try {
            scorer.evaluate(new Samples<>(sample), params -> "expected",
                    EvaluationStrategy.toAdvisory(new JudgeStrategy()));
        } finally {
            logger.removeHandler(handler);
        }

        assertThat(messages).anySatisfy(m -> assertThat(m)
                .contains("Evaluation of sample `Sample` with strategy `JudgeStrategy (advisory)`"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void throwingFunctionShouldBlockEvenWithAdvisoryStrategies() {
        scorer = new Scorer(1);
        EvaluationSample<String> sample = new EvaluationSample<>("Sample", new Parameters(), "expected", List.of());
        EvaluationStrategy<String> judge = (s, actual) -> EvaluationResult.fromBoolean(true);

        EvaluationReport<String> report = scorer.evaluate(new Samples<>(sample), params -> {
            throw new IllegalStateException("boom");
        }, EvaluationStrategy.toAdvisory(judge));

        assertThat(report.evaluations()).hasSize(1);
        assertThat(report.evaluations().get(0).advisory()).isFalse();
        assertThat(report.evaluations().get(0).thrown()).isNotNull();
        assertThat(report.score()).isEqualTo(0.0);
    }

    @SuppressWarnings("unchecked")
    @Test
    void advisoryStrategyShouldBeReportedButNotScored() {
        scorer = new Scorer(1);
        EvaluationSample<String> sample = new EvaluationSample<>("Sample", new Parameters(), "expected", List.of());
        EvaluationStrategy<String> blocking = (s, actual) -> EvaluationResult.fromBoolean(true);
        EvaluationStrategy<String> judge = (s, actual) -> EvaluationResult.failed("judge disagrees");

        EvaluationReport<String> report = scorer.evaluate(new Samples<>(sample), params -> "expected",
                blocking, EvaluationStrategy.toAdvisory(judge));

        assertThat(report.evaluations()).hasSize(2);
        assertThat(report.evaluations().get(0).advisory()).isFalse();
        assertThat(report.evaluations().get(1).advisory()).isTrue();
        assertThat(report.evaluations().get(1).passed()).isFalse();
        assertThat(report.evaluations().get(1).explanation()).isEqualTo("judge disagrees");
        assertThat(report.score()).isEqualTo(100.0);
        assertThat(report.advisoryScore()).isEqualTo(0.0);
    }

    @SuppressWarnings("unchecked")
    @Test
    void evaluateShouldReturnCorrectReport() {
        scorer = new Scorer(2);

        EvaluationSample<String> sample1 = new EvaluationSample<>(
                "Sample1",
                new Parameters().add(new Parameter.UnnamedParameter("param1")),
                "expected1:param1",
                List.of("tag1", "tag2"));

        EvaluationSample<String> sample2 = new EvaluationSample<>(
                "Sample2",
                new Parameters().add(new Parameter.UnnamedParameter("param2")),
                "expected2",
                List.of("tag2"));

        Function<Parameters, String> mockFunction = params -> "expected1:param1";
        EvaluationStrategy<String> strategy = (sample, actual) -> EvaluationResult
                .fromBoolean(actual.equals(sample.expectedOutput()));

        Samples<String> samples = new Samples<>(sample1, sample2);
        EvaluationReport<String> report = scorer.evaluate(samples, mockFunction, strategy);

        assertThat(report).isNotNull();
        assertThat(report.score()).isEqualTo(50.0); // Only one sample should pass.
        assertThat(report.evaluations()).hasSize(2);

        var actualEvaluations = report.evaluations().stream()
                .map(
                        e -> "%s[%s;%s=%s]"
                                .formatted(
                                        e.sample().name(), e.sample().expectedOutput(), e.result(), e.passed()))
                .toList();
        assertThat(actualEvaluations)
                .containsExactly(
                        "Sample1[expected1:param1;expected1:param1=true]",
                        "Sample2[expected2;expected1:param1=false]");
    }

    @SuppressWarnings("unchecked")
    @Test
    void evaluateShouldReturnCorrectlyOrderedReport() {
        scorer = new Scorer(2);
        var sleeps = Stream.of(25l, 0l);
        var samples = new Samples<>(
                sleeps
                        .map(
                                sleep -> new EvaluationSample<>(
                                        "%s".formatted(sleep),
                                        new Parameters().add(new Parameter.UnnamedParameter(sleep)),
                                        "irrelevant-for-this-test",
                                        List.of()))
                        .toList());

        var actual = scorer.evaluate(samples, this::sleep, (sample, actualOutput) -> EvaluationResult.fromBoolean(true));

        var actualOrder = actual.evaluations().stream().map(e -> e.sample().name()).toList();
        assertThat(actualOrder).containsExactly("25", "0");
    }

    private String sleep(Parameters params) {
        long ms = params.get(0);
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
        return "sleeped %s".formatted(ms);
    };

    @Test
    @SuppressWarnings("unchecked")
    void evaluateShouldHandleExceptionsInFunction() {
        scorer = new Scorer();
        EvaluationSample<String> sample = new EvaluationSample<>(
                "Sample1",
                new Parameters().add(new Parameter.UnnamedParameter("param1")),
                "expected",
                List.of());

        Function<Parameters, String> mockFunction = params -> {
            throw new RuntimeException("Test exception");
        };

        EvaluationStrategy<String> strategy = (s, actual) -> EvaluationResult.fromBoolean(false);

        Samples<String> samples = new Samples<>(sample);
        EvaluationReport<String> report = scorer.evaluate(samples, mockFunction, strategy);

        assertThat(report).isNotNull();
        assertThat(report.score()).isEqualTo(0.0); // All evaluations should fail.
        assertThat(report.evaluations()).hasSize(1);
        assertThat(report.evaluations().get(0).passed()).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void evaluateShouldHandleMultipleStrategies() {
        scorer = new Scorer();

        EvaluationSample<String> sample = new EvaluationSample<>(
                "Sample1",
                new Parameters().add(new Parameter.UnnamedParameter("param1")),
                "expected",
                List.of());

        Function<Parameters, String> mockFunction = params -> "expected";

        EvaluationStrategy<String> strategy1 = (s, actual) -> EvaluationResult.fromBoolean(actual.equals("expected"));
        EvaluationStrategy<String> strategy2 = (s, actual) -> EvaluationResult.fromBoolean(actual.length() > 3);

        Samples<String> samples = new Samples<>(sample);
        EvaluationReport<String> report = scorer.evaluate(samples, mockFunction, strategy1, strategy2);

        assertThat(report).isNotNull();
        assertThat(report.score()).isEqualTo(100.0); // Both strategies should pass for the sample.
        assertThat(report.evaluations()).hasSize(2); // One result per strategy.
        report.evaluations().forEach(e -> assertThat(e.passed()).isTrue());
    }

    @SuppressWarnings("unchecked")
    @Test
    void resultsRecordTheirTrialAndStrategy() {
        scorer = new Scorer(2, 2);
        EvaluationSample<String> sample = new EvaluationSample<>("S", new Parameters(), "ok", List.of());
        EvaluationStrategy<String> exact = (s, actual) -> EvaluationResult.fromBoolean(actual.equals("ok"));
        EvaluationStrategy<String> judge = EvaluationStrategy
                .toAdvisory((s, actual) -> EvaluationResult.failed("too short"));

        EvaluationReport<String> report = scorer.evaluate(new Samples<>(sample), params -> "ok", exact, judge);

        assertThat(report.evaluations()).extracting(e -> e.trial() + " " + e.strategy())
                .containsExactly("1 lambda", "1 lambda (advisory)", "2 lambda", "2 lambda (advisory)");
        assertThat(report.evaluations().get(1).explanation()).isEqualTo("too short");
    }

    @SuppressWarnings("unchecked")
    @Test
    void aSampleThatCannotBeExecutedRecordsItsTrialButNoStrategy() {
        scorer = new Scorer(1, 2);
        EvaluationSample<String> sample = new EvaluationSample<>("S", new Parameters(), "ok", List.of());
        EvaluationStrategy<String> exact = (s, actual) -> EvaluationResult.fromBoolean(true);

        EvaluationReport<String> report = scorer.evaluate(new Samples<>(sample), params -> {
            throw new IllegalStateException("down");
        }, exact);

        assertThat(report.evaluations()).extracting(e -> e.trial() + " " + e.strategy())
                .containsExactlyInAnyOrder("1 null", "2 null");
    }

    @SuppressWarnings("unchecked")
    @Test
    void evaluateShouldRunEachSampleForTheConfiguredNumberOfTrials() {
        scorer = new Scorer(2, 3);

        EvaluationSample<String> flaky = new EvaluationSample<>(
                "Flaky", new Parameters().add(new Parameter.UnnamedParameter("flaky")), "ok", List.of("flaky"));
        EvaluationSample<String> stable = new EvaluationSample<>(
                "Stable", new Parameters().add(new Parameter.UnnamedParameter("stable")), "ok", List.of("stable"));

        // The flaky sample answers wrongly on every second call, the stable one always answers correctly.
        AtomicInteger flakyCalls = new AtomicInteger();
        Function<Parameters, String> function = params -> "flaky".equals(params.get(0))
                && flakyCalls.incrementAndGet() % 2 == 0 ? "ko" : "ok";
        EvaluationStrategy<String> strategy = (sample, actual) -> EvaluationResult
                .fromBoolean(actual.equals(sample.expectedOutput()));

        EvaluationReport<String> report = scorer.evaluate(new Samples<>(flaky, stable), function, strategy);

        assertThat(report.trials()).isEqualTo(3);
        assertThat(report.evaluations()).hasSize(6);
        assertThat(report.evaluations().stream().map(e -> e.sample().name()).toList())
                .containsExactly("Flaky", "Flaky", "Flaky", "Stable", "Stable", "Stable");
        assertThat(report.scoreForSample("Flaky")).isCloseTo(66.67, within(0.01));
        assertThat(report.scoreForSample("Stable")).isEqualTo(100.0);
        assertThat(report.score()).isCloseTo(83.33, within(0.01));
        assertThat(report.scoreForTag("flaky")).isCloseTo(66.67, within(0.01));
    }

    @Test
    void trialsMustBeAtLeastOne() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new Scorer(1, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
