package io.quarkiverse.langchain4j.testing.evaluation;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Report formatter that generates JSON reports.
 * <p>
 * This formatter generates machine-readable JSON reports with:
 * </p>
 * <ul>
 * <li>Global score and summary statistics</li>
 * <li>Scores per tag (if samples have tags)</li>
 * <li>Detailed evaluation results</li>
 * </ul>
 */
public class JsonReportFormatter implements ReportFormatter {

    @Override
    public String format() {
        return "json";
    }

    @Override
    public String fileExtension() {
        return ".json";
    }

    @Override
    public <T> String format(EvaluationReport<T> report, Map<String, Object> config) {
        boolean pretty = (boolean) config.getOrDefault("pretty", true);
        String indent = pretty ? "  " : "";
        String newline = pretty ? "\n" : "";

        StringBuilder json = new StringBuilder();
        json.append("{").append(newline);

        // Global score and statistics
        appendField(json, "globalScore", String.format("%.2f", report.score()), indent, newline);
        json.append(",").append(newline);
        appendField(json, "standardError", String.format("%.2f", report.standardError()), indent, newline);
        json.append(",").append(newline);
        EvaluationReport.Interval interval = report.confidenceInterval();
        json.append(indent).append("\"confidenceInterval\": {").append(newline);
        appendField(json, "low", String.format("%.2f", interval.low()), indent + indent, newline);
        json.append(",").append(newline);
        appendField(json, "high", String.format("%.2f", interval.high()), indent + indent, newline);
        json.append(newline).append(indent).append("}");
        json.append(",").append(newline);
        appendField(json, "trials", String.valueOf(report.trials()), indent, newline);
        json.append(",").append(newline);
        json.append(indent).append("\"strategies\": [");
        for (int i = 0; i < report.strategies().size(); i++) {
            if (i > 0) {
                json.append(", ");
            }
            json.append("\"").append(escapeJson(report.strategies().get(i))).append("\"");
        }
        json.append("]");
        json.append(",").append(newline);
        appendField(json, "advisoryScore", String.format("%.2f", report.advisoryScore()), indent, newline);
        json.append(",").append(newline);

        long advisory = report.evaluations().stream().filter(Scorer.EvaluationResult::advisory).count();
        long passed = report.evaluations().stream().filter(e -> !e.advisory() && e.passed()).count();
        long failed = report.evaluations().size() - advisory - passed;
        long samples = report.evaluations().stream().map(e -> e.sample().name()).distinct().count();

        appendField(json, "totalSamples", String.valueOf(samples), indent, newline);
        json.append(",").append(newline);
        appendField(json, "totalEvaluations", String.valueOf(report.evaluations().size()), indent, newline);
        json.append(",").append(newline);
        appendField(json, "advisoryEvaluations", String.valueOf(advisory), indent, newline);
        json.append(",").append(newline);
        appendField(json, "passed", String.valueOf(passed), indent, newline);
        json.append(",").append(newline);
        appendField(json, "failed", String.valueOf(failed), indent, newline);

        // Tag scores
        List<String> tags = report.evaluations().stream()
                .filter(e -> !e.advisory())
                .flatMap(e -> e.sample().tags().stream())
                .distinct()
                .toList();

        if (!tags.isEmpty()) {
            json.append(",").append(newline);
            json.append(indent).append("\"tagScores\": {").append(newline);

            for (int i = 0; i < tags.size(); i++) {
                String tag = tags.get(i);
                double tagScore = report.scoreForTag(tag);
                appendField(json, tag, String.format("%.2f", tagScore), indent + indent, newline);
                if (i < tags.size() - 1) {
                    json.append(",");
                }
                json.append(newline);
            }

            json.append(indent).append("}");
        }

        // Evaluations
        json.append(",").append(newline);
        json.append(indent).append("\"evaluations\": [").append(newline);

        for (int i = 0; i < report.evaluations().size(); i++) {
            Scorer.EvaluationResult<T> eval = report.evaluations().get(i);

            json.append(indent).append(indent).append("{").append(newline);
            appendString(json, "name", eval.sample().name(), indent + indent + indent, newline);
            json.append(",").append(newline);
            appendField(json, "passed", String.valueOf(eval.passed()), indent + indent + indent, newline);
            json.append(",").append(newline);
            appendField(json, "advisory", String.valueOf(eval.advisory()), indent + indent + indent, newline);
            json.append(",").append(newline);
            appendString(json, "expectedOutput", String.valueOf(eval.sample().expectedOutput()),
                    indent + indent + indent, newline);
            json.append(",").append(newline);
            Optional<String> fingerprint = eval.sample().fingerprint();
            if (fingerprint.isPresent()) {
                appendString(json, "fingerprint", fingerprint.get(), indent + indent + indent, newline);
                json.append(",").append(newline);
            }
            if (eval.result() == null) {
                json.append(indent).append(indent).append(indent).append("\"actualOutput\": null");
            } else {
                appendString(json, "actualOutput", String.valueOf(eval.result()), indent + indent + indent, newline);
            }
            if (eval.trial() > 0) {
                json.append(",").append(newline);
                appendField(json, "trial", String.valueOf(eval.trial()), indent + indent + indent, newline);
            }
            if (eval.strategy() != null) {
                json.append(",").append(newline);
                appendString(json, "strategy", eval.strategy(), indent + indent + indent, newline);
            }
            if (eval.thrown() != null) {
                json.append(",").append(newline);
                appendString(json, "error", describe(eval.thrown()), indent + indent + indent, newline);
            } else if (eval.explanation() != null && !eval.explanation().isBlank()) {
                json.append(",").append(newline);
                appendString(json, "explanation", eval.explanation(), indent + indent + indent, newline);
            }

            if (!eval.sample().tags().isEmpty()) {
                json.append(",").append(newline);
                json.append(indent).append(indent).append(indent).append("\"tags\": [");
                for (int j = 0; j < eval.sample().tags().size(); j++) {
                    json.append("\"").append(escapeJson(eval.sample().tags().get(j))).append("\"");
                    if (j < eval.sample().tags().size() - 1) {
                        json.append(", ");
                    }
                }
                json.append("]");
            }

            json.append(newline).append(indent).append(indent).append("}");
            if (i < report.evaluations().size() - 1) {
                json.append(",");
            }
            json.append(newline);
        }

        json.append(indent).append("]").append(newline);
        json.append("}");

        return json.toString();
    }

    /**
     * The innermost cause, which names what went wrong rather than which step it interrupted.
     */
    static String describe(Throwable thrown) {
        Throwable cause = thrown;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause.getMessage() == null ? cause.getClass().getName()
                : cause.getClass().getName() + ": " + cause.getMessage();
    }

    private void appendString(StringBuilder json, String key, String value, String indent, String newline) {
        json.append(indent).append("\"").append(escapeJson(key)).append("\": ");
        json.append("\"").append(escapeJson(value)).append("\"");
    }

    private void appendField(StringBuilder json, String key, String value, String indent, String newline) {
        json.append(indent).append("\"").append(escapeJson(key)).append("\": ");
        if (isNumericOrBoolean(value)) {
            json.append(value);
        } else {
            json.append("\"").append(value).append("\"");
        }
    }

    private boolean isNumericOrBoolean(String value) {
        return value.equals("true") || value.equals("false") || value.matches("-?\\d+(\\.\\d+)?");
    }

    private String escapeJson(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder escaped = new StringBuilder(value.length());
        for (char c : value.toCharArray()) {
            switch (c) {
                case '\\' -> escaped.append("\\\\");
                case '"' -> escaped.append("\\\"");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (c < 0x20) {
                        escaped.append(String.format("\\u%04x", (int) c));
                    } else {
                        escaped.append(c);
                    }
                }
            }
        }
        return escaped.toString();
    }
}
