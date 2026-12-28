package io.quarkiverse.langchain4j.sample.compaction;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import jakarta.inject.Inject;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import dev.langchain4j.model.chat.ChatModel;
import io.quarkiverse.langchain4j.ModelName;
import io.quarkiverse.langchain4j.compaction.CompactionReport;
import io.quarkiverse.langchain4j.testing.evaluation.compaction.AnswerModel;
import io.quarkiverse.langchain4j.testing.evaluation.compaction.CompactionEvaluation;
import io.quarkiverse.langchain4j.testing.evaluation.compaction.CompactionEvaluationReport;
import io.quarkiverse.langchain4j.testing.evaluation.compaction.CompactionEvaluationReport.Result;
import io.quarkiverse.langchain4j.testing.evaluation.compaction.JudgeModel;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;

/**
 * Compares the {@code fact-ledger} strategy, alone and as the first step of a pipeline, with the strategies it could
 * replace, on the three recorded conversations. It is an experiment: the strategy is not in a released version, so run
 * it against the snapshot, with
 * {@code mvn test -Dtest=FactLedgerEvaluationTest -Devaluate-strategies=true -Dquarkus-langchain4j.version=999-SNAPSHOT}.
 * <p>
 * The rows are compaction profiles. The new ones are declared by {@link Rows}, not in {@code application.properties}: a
 * released version does not know the strategy and would not start with it. The outage conversation uses the 6k-token
 * window of {@link StrategyEvaluationTest}, the two others the 8k-token window of {@link CompactionEvaluationTest} (the
 * profiles ending with {@code -8k}).
 * <p>
 * New rows:
 * <ul>
 * <li>{@code tool-output-prefix-300}: {@code tool-output-pruning} with previews of 300 characters, the control of
 * {@code fact-ledger}, which spends at most the same number of characters;</li>
 * <li>{@code fact-ledger}: the details of the pruned tool outputs that a decision model ranks first go into one
 * message, the ledger;</li>
 * <li>{@code pipeline-ledger}: the default pipeline, with {@code fact-ledger} in place of {@code tool-output-pruning};</li>
 * <li>{@code pipeline-ledger-window}: the fact ledger, duplicate collapse, then the token window, so no chat model is
 * called.</li>
 * </ul>
 * Two conversations have fewer rows, because a replay fails with a {@code CompactionException} when a view exceeds its
 * window. {@code time-decay} only runs on the outage: the two other conversations have no timestamps, so it would keep
 * everything. {@code tool-output-prefix-300} does not run on the trip planning: it is mostly plain conversation, which
 * pruning does not compact, and with 300 characters per tool output it exceeds the window.
 */
@QuarkusTest
@TestProfile(FactLedgerEvaluationTest.Rows.class)
@EnabledIfEnvironmentVariable(named = "QUARKUS_LANGCHAIN4J_OPENAI_API_KEY", matches = ".+")
@EnabledIfSystemProperty(named = "evaluate-strategies", matches = "true")
class FactLedgerEvaluationTest {

    @Inject
    @AnswerModel
    ChatModel assistant;

    @Inject
    @ModelName("judge")
    @JudgeModel
    ChatModel judge;

    @Inject
    StrategyEvaluationTest.Latencies latencies;

    @CompactionEvaluation(conversation = "conversations/outage.jsonl", questions = "conversations/outage.questions.json", profiles = {
            "tool-output-pruning", "rolling-summary", "anchored-summary", "time-decay", "pipeline", "tool-output-prefix-300",
            "fact-ledger", "pipeline-ledger", "pipeline-ledger-window" }, repeats = 3)
    void outage(CompactionEvaluationReport report) throws IOException {
        write("outage", "6000", report);
    }

    @CompactionEvaluation(conversation = "conversations/incident.jsonl", questions = "conversations/incident.questions.json", profiles = {
            "tool-output-pruning-8k", "rolling-summary-8k", "anchored-summary-8k", "pipeline-8k", "tool-output-prefix-300-8k",
            "fact-ledger-8k", "pipeline-ledger-8k", "pipeline-ledger-window-8k" }, repeats = 3)
    void incident(CompactionEvaluationReport report) throws IOException {
        write("incident", "8000", report);
    }

    @CompactionEvaluation(conversation = "conversations/trip-planning.jsonl", questions = "conversations/trip-planning.questions.json", profiles = {
            "tool-output-pruning-8k", "rolling-summary-8k", "anchored-summary-8k", "pipeline-8k", "fact-ledger-8k",
            "pipeline-ledger-8k", "pipeline-ledger-window-8k" }, repeats = 3)
    void tripPlanning(CompactionEvaluationReport report) throws IOException {
        write("trip-planning", "8000", report);
    }

    private void write(String conversation, String window, CompactionEvaluationReport report) throws IOException {
        Path file = Path.of("target/compaction-evaluation/FactLedgerEvaluationTest-" + conversation
                + "-summary.md");
        Files.createDirectories(file.getParent());
        Files.writeString(file, summary(conversation, window, report));
        // otherwise the questions, not the strategies, are the problem
        assertTrue(report.recall(CompactionEvaluationReport.FULL_HISTORY) >= 0.9, "full-history recall");
    }

    private String summary(String conversation, String window, CompactionEvaluationReport report) {
        boolean outage = conversation.equals("outage");
        StringBuilder md = new StringBuilder("# Compaction strategies on the ").append(conversation)
                .append(" conversation\n\n");
        md.append("Budget: ").append(window).append("-token window, 1000 reserved, trigger 80%, target 60%. Latency is")
                .append(" the time spent compacting while replaying the conversation, including summarizer, embedding")
                .append(" and decision model calls.");
        if (outage) {
            md.append(" Tool-only recall is the recall on the ").append(ToolOnly.TOOL_ONLY_QUESTIONS.size())
                    .append(" questions whose answer only a tool output states.");
        }
        md.append("\n\n| Strategy | Token savings | Recall |").append(outage ? " Tool-only recall |" : "")
                .append(" Compactions | Latency total | Latency max |\n");
        md.append("| --- | ---: | ---: |").append(outage ? " ---: |" : "").append(" ---: | ---: | ---: |\n");
        for (Result r : report.results()) {
            long total = 0;
            long max = 0;
            for (CompactionReport run : latencies.of(r.name())) {
                long millis = run.duration().toMillis();
                total += millis;
                max = Math.max(max, millis);
            }
            md.append(String.format(Locale.ROOT, "| %s | %.0f%% | %.0f%% |", r.name(), r.savings() * 100,
                    r.recall() * 100));
            if (outage) {
                md.append(String.format(Locale.ROOT, " %.0f%% |",
                        ToolOnly.toolOnlyRecall(report, r.name()) * 100));
            }
            md.append(String.format(Locale.ROOT, " %d | %d ms | %d ms |%n", r.compactions(), total, max));
        }
        // what each strategy did, to explain the numbers (which pipeline steps ran, how many details the ledger kept...)
        md.append("\n## Last compaction notes\n\n");
        for (Result r : report.results()) {
            List<CompactionReport> runs = latencies.of(r.name());
            if (!runs.isEmpty()) {
                md.append("- **").append(r.name()).append("**: ").append(runs.getLast().notes()).append('\n');
            }
        }
        return md.toString();
    }

    /**
     * The questions of the outage conversation whose answer no user nor assistant message states, and the recall on
     * them.
     */
    static final class ToolOnly {

        /**
         * The commit is only in the output of {@code listDeployments}, the previous limit in the outputs of
         * {@code queryLogs} and {@code diffConfig}, and the on-call engineer in the output of {@code readRunbook}.
         */
        static final List<String> TOOL_ONLY_QUESTIONS = List.of(
                "Which commit introduced the problem?",
                "What was the card vault connection limit before the faulty release?",
                "Who is on call for the card vault team?");

        private ToolOnly() {
        }

        /**
         * @return the mean grade of the answers given with the view of the profile to the {@link #TOOL_ONLY_QUESTIONS}
         */
        static double toolOnlyRecall(CompactionEvaluationReport report, String profile) {
            double total = 0;
            int count = 0;
            for (CompactionEvaluationReport.Answer answer : report.answers()) {
                if (answer.view().equals(profile) && TOOL_ONLY_QUESTIONS.contains(answer.question())) {
                    total += answer.grade().score;
                    count++;
                }
            }
            return count == 0 ? Double.NaN : total / count;
        }
    }

    /**
     * The compaction profiles of the rows that {@code application.properties} does not declare: the new rows for the
     * 6k-token window, and every row for the 8k-token window.
     */
    public static class Rows implements QuarkusTestProfile {

        @Override
        public Map<String, String> getConfigOverrides() {
            Map<String, String> config = new HashMap<>();
            // the decision model of the fact ledger
            config.put("quarkus.langchain4j.compaction.decision.model-name", "ranking");
            config.put("quarkus.langchain4j.openai.ranking.api-key", "${QUARKUS_LANGCHAIN4J_OPENAI_API_KEY:}");
            newRows(config, "", "6000");
            existingRows(config, "-8k", "8000");
            newRows(config, "-8k", "8000");
            return config;
        }

        /** the rows of StrategyEvaluationTest that the fact ledger is compared with, but time-decay */
        private static void existingRows(Map<String, String> config, String suffix, String window) {
            row(config, "tool-output-pruning" + suffix, window, "strategy", "tool-output-pruning",
                    "tool-output-pruning.keep-last-turns", "2");
            row(config, "rolling-summary" + suffix, window, "strategy", "rolling-summary",
                    "summary.keep-last-turns", "4");
            row(config, "anchored-summary" + suffix, window, "strategy", "anchored-summary",
                    "summary.keep-last-turns", "4", "summary.anchor-turns", "1");
            row(config, "pipeline" + suffix, window, "strategy", "pipeline",
                    "pipeline.steps", "tool-output-pruning,duplicate-collapse,rolling-summary,token-window",
                    "tool-output-pruning.keep-last-turns", "2", "summary.keep-last-turns", "4");
        }

        private static void newRows(Map<String, String> config, String suffix, String window) {
            row(config, "tool-output-prefix-300" + suffix, window, "strategy", "tool-output-pruning",
                    "tool-output-pruning.keep-last-turns", "2", "tool-output-pruning.preview-chars", "300");
            row(config, "fact-ledger" + suffix, window, "strategy", "fact-ledger",
                    "tool-output-pruning.keep-last-turns", "2", "tool-output-pruning.preview-chars", "300");
            row(config, "pipeline-ledger" + suffix, window, "strategy", "pipeline",
                    "pipeline.steps", "fact-ledger,duplicate-collapse,rolling-summary,token-window",
                    "tool-output-pruning.keep-last-turns", "2", "tool-output-pruning.preview-chars", "300",
                    "summary.keep-last-turns", "4");
            row(config, "pipeline-ledger-window" + suffix, window, "strategy", "pipeline",
                    "pipeline.steps", "fact-ledger,duplicate-collapse,token-window",
                    "tool-output-pruning.keep-last-turns", "2", "tool-output-pruning.preview-chars", "300");
        }

        /**
         * @param properties the properties of the profile, as key and value pairs
         */
        private static void row(Map<String, String> config, String name, String window, String... properties) {
            String prefix = "quarkus.langchain4j.compaction.profiles." + name + ".";
            for (int i = 0; i < properties.length; i += 2) {
                config.put(prefix + properties[i], properties[i + 1]);
            }
            config.put(prefix + "budget.context-window", window);
            config.put(prefix + "budget.reserved-completion-tokens", "1000");
        }
    }
}
