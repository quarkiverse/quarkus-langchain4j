package io.quarkiverse.langchain4j.testing.evaluation;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * The comparison of a report with the baseline of a previous run, paired per sample.
 * <p>
 * Each sample present in both runs contributes the difference between its current and its baseline score, in
 * points. Pairing cancels the difficulty of the samples, so the mean difference is a much tighter estimate of
 * what changed than the difference of the two global scores. Only blocking evaluations are paired; advisory
 * evaluations are summarised separately by {@link #advisoryDifference()}.
 * </p>
 *
 * @param differences one entry per sample present in both runs, in report order
 * @param added the names of the samples present in the current run only
 * @param removed the names of the samples present in the baseline only
 * @param advisoryDifference the mean difference of the advisory sample scores, in points, or 0.0 if there are none
 * @param incompatibility why the runs cannot be compared, for instance because they used a different number of
 *        trials; empty when they can. When present, {@code differences}, {@code added}, {@code removed} and
 *        {@code redefined} are empty.
 * @param redefined the names of the samples present in both runs whose parameters or expected output changed, see
 *        {@link EvaluationSample#fingerprint()}; they are not compared
 */
public record BaselineComparison(List<SampleDifference> differences, List<String> added, List<String> removed,
        double advisoryDifference, Optional<String> incompatibility, List<String> redefined) {

    /**
     * The 97.5th percentile of Student's t-distribution for 1 to 30 degrees of freedom, which bounds a two-sided 95%
     * confidence interval. With the few samples evaluations usually have, the normal value of 1.96 would make the
     * interval much too narrow.
     */
    private static final double[] T_975 = { 12.706, 4.303, 3.182, 2.776, 2.571, 2.447, 2.365, 2.306, 2.262, 2.228,
            2.201, 2.179, 2.160, 2.145, 2.131, 2.120, 2.110, 2.101, 2.093, 2.086, 2.080, 2.074, 2.069, 2.064, 2.060,
            2.056, 2.052, 2.048, 2.045, 2.042 };
    private static final double Z_975 = 1.959964;

    public BaselineComparison {
        differences = List.copyOf(differences);
        added = List.copyOf(added);
        removed = List.copyOf(removed);
        redefined = List.copyOf(redefined);
    }

    /**
     * A comparison in which every sample present in both runs was compared.
     *
     * @param differences one entry per sample present in both runs, in report order
     * @param added the names of the samples present in the current run only
     * @param removed the names of the samples present in the baseline only
     * @param advisoryDifference the mean difference of the advisory sample scores, in points
     * @param incompatibility why the runs cannot be compared, empty when they can
     */
    public BaselineComparison(List<SampleDifference> differences, List<String> added, List<String> removed,
            double advisoryDifference, Optional<String> incompatibility) {
        this(differences, added, removed, advisoryDifference, incompatibility, List.of());
    }

    /**
     * The score of one sample in both runs.
     *
     * @param name the sample name
     * @param baselineScore the score in the baseline, between 0.0 and 100.0
     * @param currentScore the score in the current run, between 0.0 and 100.0
     */
    public record SampleDifference(String name, double baselineScore, double currentScore) {

        /**
         * @return the current score minus the baseline score, in points
         */
        public double difference() {
            return currentScore - baselineScore;
        }
    }

    /**
     * @return the mean of the paired differences, in points; positive means the current run is better
     */
    public double meanDifference() {
        return Arrays.stream(differenceValues()).average().orElse(0.0);
    }

    /**
     * The standard error of the mean difference, in points, 0.0 with fewer than two paired samples.
     *
     * @return the standard error
     */
    public double standardError() {
        int n = differences.size();
        if (n < 2) {
            return 0.0;
        }
        double mean = meanDifference();
        double variance = Arrays.stream(differenceValues()).map(d -> (d - mean) * (d - mean)).sum() / (n - 1);
        return Math.sqrt(variance / n);
    }

    /**
     * The 95% confidence interval of the mean difference, from Student's t-distribution with one degree of freedom
     * less than the number of paired samples. With fewer than two paired samples there is no spread to estimate, and
     * the interval is the mean itself.
     *
     * @return the interval, in points, clamped to {@code [-100.0, 100.0]}
     */
    public EvaluationReport.Interval confidenceInterval() {
        double margin = differences.size() < 2 ? 0.0 : t975(differences.size() - 1) * standardError();
        return new EvaluationReport.Interval(Math.max(-100.0, meanDifference() - margin),
                Math.min(100.0, meanDifference() + margin));
    }

    /**
     * @return the samples whose score is lower than in the baseline
     */
    public List<SampleDifference> regressions() {
        return differences.stream().filter(d -> d.difference() < 0).toList();
    }

    /**
     * The table up to 30 degrees of freedom, then the Cornish-Fisher expansion, within 0.001 of the exact value there.
     */
    private static double t975(int degreesOfFreedom) {
        if (degreesOfFreedom <= T_975.length) {
            return T_975[degreesOfFreedom - 1];
        }
        double z = Z_975;
        double df = degreesOfFreedom;
        return z + (z * z * z + z) / (4 * df) + (5 * Math.pow(z, 5) + 16 * z * z * z + 3 * z) / (96 * df * df);
    }

    private double[] differenceValues() {
        return differences.stream().mapToDouble(SampleDifference::difference).toArray();
    }
}
