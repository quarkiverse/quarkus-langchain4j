package io.quarkiverse.langchain4j.testing.evaluation;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JsonReportFormatterTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldReturnCorrectFormat() {
        JsonReportFormatter formatter = new JsonReportFormatter();
        assertThat(formatter.format()).isEqualTo("json");
    }

    @Test
    void shouldReturnCorrectFileExtension() {
        JsonReportFormatter formatter = new JsonReportFormatter();
        assertThat(formatter.fileExtension()).isEqualTo(".json");
    }

    @Test
    void writesStrategies() throws IOException {
        EvaluationReport<String> report = new EvaluationReport<>(List.of(), 1, List.of("A", "B (advisory)"));

        String json = new JsonReportFormatter().format(report, Map.of("pretty", true));

        assertThat(new tools.jackson.databind.ObjectMapper().readTree(json).get("strategies"))
                .extracting(n -> n.asString()).containsExactly("A", "B (advisory)");
    }

    @Test
    void shouldFormatReportWithPrettyPrint() {
        // Create test data
        Parameters params1 = new Parameters();
        params1.add(new Parameter.UnnamedParameter("input1"));
        EvaluationSample<String> sample1 = new EvaluationSample<>("Sample1", params1, "expected1", List.of("tag1"));

        Parameters params2 = new Parameters();
        params2.add(new Parameter.UnnamedParameter("input2"));
        EvaluationSample<String> sample2 = new EvaluationSample<>("Sample2", params2, "expected2", List.of("tag2"));

        Scorer.EvaluationResult<String> result1 = Scorer.EvaluationResult.fromCompletedEvaluation(
                sample1, "expected1", EvaluationResult.fromBoolean(true));
        Scorer.EvaluationResult<String> result2 = Scorer.EvaluationResult.fromCompletedEvaluation(
                sample2, "actual2", EvaluationResult.fromBoolean(false));

        EvaluationReport<String> report = new EvaluationReport<>(List.of(result1, result2));

        // Format with pretty print
        JsonReportFormatter formatter = new JsonReportFormatter();
        String json = formatter.format(report, Map.of("pretty", true));

        // Verify JSON structure
        assertThat(json).contains("\"globalScore\": 50.00");
        assertThat(json).contains("\"totalSamples\": 2");
        assertThat(json).contains("\"passed\": 1");
        assertThat(json).contains("\"failed\": 1");
        assertThat(json).contains("\"tagScores\"");
        assertThat(json).contains("\"tag1\": 100.00");
        assertThat(json).contains("\"tag2\": 0.00");
        assertThat(json).contains("\"evaluations\"");
        assertThat(json).contains("\"name\": \"Sample1\"");
        assertThat(json).contains("\"name\": \"Sample2\"");
        assertThat(json).contains("\"expectedOutput\": \"expected1\"");
        assertThat(json).contains("\"actualOutput\": \"expected1\"");
        assertThat(json).contains("\"actualOutput\": \"actual2\"");

        // Verify pretty printing (newlines and indentation)
        assertThat(json).contains("\n");
        assertThat(json).contains("  ");
    }

    @Test
    void shouldFormatReportWithoutPrettyPrint() {
        // Create test data
        Parameters params = new Parameters();
        params.add(new Parameter.UnnamedParameter("input"));
        EvaluationSample<String> sample = new EvaluationSample<>("Sample", params, "expected", List.of());

        Scorer.EvaluationResult<String> result = Scorer.EvaluationResult.fromCompletedEvaluation(
                sample, "actual", EvaluationResult.fromBoolean(true));

        EvaluationReport<String> report = new EvaluationReport<>(List.of(result));

        // Format without pretty print
        JsonReportFormatter formatter = new JsonReportFormatter();
        String json = formatter.format(report, Map.of("pretty", false));

        // Verify compact format (no newlines)
        assertThat(json).doesNotContain("\n");
        assertThat(json).contains("\"globalScore\":");
        assertThat(json).contains("\"totalSamples\": 1");
    }

    @Test
    void shouldEscapeSpecialCharactersInJson() {
        // Create test data with special characters
        Parameters params = new Parameters();
        params.add(new Parameter.UnnamedParameter("input"));
        EvaluationSample<String> sample = new EvaluationSample<>(
                "Sample\"With\"Quotes",
                params,
                "expected\nwith\nnewlines\tand\ttabs",
                List.of("tag\\with\\backslash"));

        Scorer.EvaluationResult<String> result = Scorer.EvaluationResult.fromCompletedEvaluation(
                sample,
                "actual\"value\"",
                EvaluationResult.fromBoolean(true));

        EvaluationReport<String> report = new EvaluationReport<>(List.of(result));

        // Format
        JsonReportFormatter formatter = new JsonReportFormatter();
        String json = formatter.format(report, Map.of());

        // Verify escaping
        assertThat(json).contains("\\\""); // Escaped quotes
        assertThat(json).contains("\\n"); // Escaped newlines
        assertThat(json).contains("\\t"); // Escaped tabs
        assertThat(json).contains("\\\\"); // Escaped backslashes
    }

    @Test
    void writesTrialStrategyAndWhyAnEvaluationFailed() {
        EvaluationSample<String> sample = new EvaluationSample<>("S", new Parameters(), "e", List.of());
        EvaluationReport<String> report = new EvaluationReport<>(List.of(
                Scorer.EvaluationResult.fromCompletedEvaluation(sample, "a", EvaluationResult.failed("off topic"))
                        .from(1, "Judge"),
                Scorer.EvaluationResult.fromEvaluationThrowable(sample, "a",
                        new RuntimeException("judge failed", new java.net.SocketTimeoutException("Read timed out")),
                        true).from(1, "Judge (advisory)"),
                Scorer.EvaluationResult.fromEvaluationThrowable(sample, new AssertionError("Failed to execute sample",
                        new IllegalStateException("down"))).from(2, null)));

        tools.jackson.databind.JsonNode evaluations = new tools.jackson.databind.ObjectMapper()
                .readTree(new JsonReportFormatter().format(report, Map.of())).get("evaluations");

        assertThat(evaluations.get(0).get("trial").asInt()).isEqualTo(1);
        assertThat(evaluations.get(0).get("strategy").asString()).isEqualTo("Judge");
        assertThat(evaluations.get(0).get("explanation").asString()).isEqualTo("off topic");
        assertThat(evaluations.get(0).has("error")).isFalse();
        assertThat(evaluations.get(1).get("error").asString())
                .isEqualTo("java.net.SocketTimeoutException: Read timed out");
        assertThat(evaluations.get(1).has("explanation")).isFalse();
        assertThat(evaluations.get(2).get("actualOutput").isNull()).isTrue();
        assertThat(evaluations.get(2).has("strategy")).isFalse();
        assertThat(evaluations.get(2).get("error").asString()).isEqualTo("java.lang.IllegalStateException: down");
    }

    @Test
    void writesTextAsJsonStringsEvenWhenItLooksLikeAValueOrHasControlCharacters() {
        EvaluationSample<String> sample = new EvaluationSample<>("007", new Parameters(), "true",
                List.of("say \"hi\""));
        EvaluationReport<String> report = new EvaluationReport<>(List.of(Scorer.EvaluationResult
                .fromCompletedEvaluation(sample, "bell\u0007", EvaluationResult.fromBoolean(true))));

        tools.jackson.databind.JsonNode json = new tools.jackson.databind.ObjectMapper()
                .readTree(new JsonReportFormatter().format(report, Map.of()));

        tools.jackson.databind.JsonNode evaluation = json.get("evaluations").get(0);
        assertThat(evaluation.get("name").isString()).isTrue();
        assertThat(evaluation.get("name").asString()).isEqualTo("007");
        assertThat(evaluation.get("expectedOutput").isString()).isTrue();
        assertThat(evaluation.get("actualOutput").asString()).isEqualTo("bell\u0007");
        assertThat(json.get("tagScores").has("say \"hi\"")).isTrue();
    }

    @Test
    void shouldWriteReportToFile() throws IOException {
        // Create test data
        Parameters params = new Parameters();
        params.add(new Parameter.UnnamedParameter("input"));
        EvaluationSample<String> sample = new EvaluationSample<>("Sample", params, "expected", List.of());

        Scorer.EvaluationResult<String> result = Scorer.EvaluationResult.fromCompletedEvaluation(
                sample, "actual", EvaluationResult.fromBoolean(true));

        EvaluationReport<String> report = new EvaluationReport<>(List.of(result));

        // Write to file
        JsonReportFormatter formatter = new JsonReportFormatter();
        Path outputFile = tempDir.resolve("report.json");
        formatter.write(report, outputFile, Map.of("pretty", true));

        // Verify file was created and contains valid JSON
        assertThat(outputFile).exists();
        String content = Files.readString(outputFile);
        assertThat(content).startsWith("{");
        assertThat(content).endsWith("}");
        assertThat(content).contains("\"globalScore\":");
    }

    @Test
    void shouldHandleReportWithNoTags() {
        // Create test data without tags
        Parameters params = new Parameters();
        params.add(new Parameter.UnnamedParameter("input"));
        EvaluationSample<String> sample = new EvaluationSample<>("Sample", params, "expected", List.of());

        Scorer.EvaluationResult<String> result = Scorer.EvaluationResult.fromCompletedEvaluation(
                sample, "actual", EvaluationResult.fromBoolean(true));

        EvaluationReport<String> report = new EvaluationReport<>(List.of(result));

        // Format
        JsonReportFormatter formatter = new JsonReportFormatter();
        String json = formatter.format(report, Map.of());

        // Verify no tagScores section
        assertThat(json).contains("\"globalScore\":");
        assertThat(json).contains("\"evaluations\":");
        assertThat(json).doesNotContain("\"tagScores\":");
    }

    @Test
    void shouldHandleMultipleTags() {
        // Create test data with multiple tags
        Parameters params = new Parameters();
        params.add(new Parameter.UnnamedParameter("input"));
        EvaluationSample<String> sample = new EvaluationSample<>(
                "Sample",
                params,
                "expected",
                List.of("tag1", "tag2", "tag3"));

        Scorer.EvaluationResult<String> result = Scorer.EvaluationResult.fromCompletedEvaluation(
                sample, "actual", EvaluationResult.fromBoolean(true));

        EvaluationReport<String> report = new EvaluationReport<>(List.of(result));

        // Format
        JsonReportFormatter formatter = new JsonReportFormatter();
        String json = formatter.format(report, Map.of("pretty", true));

        // Verify all tags are included
        assertThat(json).contains("\"tags\": [\"tag1\", \"tag2\", \"tag3\"]");
    }

    @Test
    void shouldReportTrialsAndConfidenceInterval() {
        EvaluationSample<String> sample1 = new EvaluationSample<>("Sample1", new Parameters(), "expected", List.of());
        EvaluationSample<String> sample2 = new EvaluationSample<>("Sample2", new Parameters(), "expected", List.of());
        List<Scorer.EvaluationResult<String>> results = List.of(
                Scorer.EvaluationResult.fromCompletedEvaluation(sample1, "expected", EvaluationResult.fromBoolean(true)),
                Scorer.EvaluationResult.fromCompletedEvaluation(sample1, "other", EvaluationResult.fromBoolean(false)),
                Scorer.EvaluationResult.fromCompletedEvaluation(sample2, "expected", EvaluationResult.fromBoolean(true)),
                Scorer.EvaluationResult.fromCompletedEvaluation(sample2, "expected", EvaluationResult.fromBoolean(true)));
        EvaluationReport<String> report = new EvaluationReport<>(results, 2);

        String output = new JsonReportFormatter().format(report, Map.of("pretty", false));

        assertThat(output).contains("\"globalScore\": 75.00");
        assertThat(output).contains("\"trials\": 2");
        assertThat(output).contains("\"standardError\": 25.00");
        assertThat(output).contains("\"confidenceInterval\": {\"low\": 26.00,\"high\": 100.00}");
        assertThat(output).contains("\"totalSamples\": 2");
        assertThat(output).contains("\"totalEvaluations\": 4");
    }

    @Test
    void shouldReportAdvisoryEvaluations() {
        EvaluationSample<String> sample = new EvaluationSample<>("Sample", new Parameters(), "expected", List.of());
        List<Scorer.EvaluationResult<String>> results = List.of(
                Scorer.EvaluationResult.fromCompletedEvaluation(sample, "expected", EvaluationResult.fromBoolean(true)),
                Scorer.EvaluationResult.fromCompletedEvaluation(sample, "expected", EvaluationResult.failed("judge"), true));
        EvaluationReport<String> report = new EvaluationReport<>(results);

        String output = new JsonReportFormatter().format(report, Map.of("pretty", false));

        assertThat(output).contains("\"globalScore\": 100.00");
        assertThat(output).contains("\"advisoryScore\": 0.00");
        assertThat(output).contains("\"totalEvaluations\": 2");
        assertThat(output).contains("\"advisoryEvaluations\": 1");
        assertThat(output).contains("\"passed\": 1,\"failed\": 0");
        assertThat(output).contains("\"passed\": true,\"advisory\": false");
        assertThat(output).contains("\"passed\": false,\"advisory\": true");
    }

    @Test
    void tagsOnlyOnAdvisoryEvaluationsShouldNotBeScored() {
        EvaluationSample<String> blocking = new EvaluationSample<>("B", new Parameters(), "expected", List.of("core"));
        EvaluationSample<String> advisory = new EvaluationSample<>("A", new Parameters(), "expected", List.of("tone"));
        EvaluationReport<String> report = new EvaluationReport<>(List.of(
                Scorer.EvaluationResult.fromCompletedEvaluation(blocking, "expected", EvaluationResult.fromBoolean(true)),
                Scorer.EvaluationResult.fromCompletedEvaluation(advisory, "expected", EvaluationResult.fromBoolean(true),
                        true)));

        String output = new JsonReportFormatter().format(report, Map.of("pretty", false));

        assertThat(output).contains("\"tagScores\": {\"core\": 100.00}");
        assertThat(output).doesNotContain("\"tone\": 0.00");
    }

    @Test
    void shouldReportTheFingerprintOfEachSample() {
        EvaluationSample<String> sample = new EvaluationSample<>("Sample", Parameters.of("question"), "answer",
                List.of());
        EvaluationReport<String> report = new EvaluationReport<>(List.of(
                Scorer.EvaluationResult.fromCompletedEvaluation(sample, "answer", EvaluationResult.fromBoolean(true))));

        String output = new JsonReportFormatter().format(report, Map.of("pretty", false));

        assertThat(output).contains("\"fingerprint\": \"" + sample.fingerprint().orElseThrow() + "\"");
    }
}
