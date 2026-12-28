package io.quarkiverse.langchain4j.compaction.strategies;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import jakarta.enterprise.inject.Default;
import jakarta.enterprise.inject.Instance;

import dev.langchain4j.model.decision.DecisionModel;
import dev.langchain4j.model.decision.request.ChoiceQuestion;
import dev.langchain4j.model.decision.request.DecisionRequest;
import dev.langchain4j.model.decision.response.ChoiceAnswer;
import dev.langchain4j.model.decision.response.DecisionResponse;
import io.quarkiverse.langchain4j.ModelName;
import io.quarkiverse.langchain4j.compaction.CompactionException;
import io.quarkiverse.langchain4j.compaction.runtime.CompactionModelsConfig;

/**
 * Ranks items with a decision model, for a strategy that keeps the best ones.
 * <p>
 * The model answers a choice question: which of the items matters most? One of the options is "none of them". An item
 * is scored by how much the model prefers it to that option, which compares items of different requests. A choice
 * makes the model compare the items: asked about each item on its own, it finds most of them worth keeping, and
 * nothing tells which ones matter most.
 */
final class DecisionRanking {

    /**
     * Characters of one request: the context, the question and its options. It keeps most requests within the context
     * of the small decision models, about 2,000 tokens. A request holds at least one item.
     */
    static final int MAX_REQUEST_CHARS = 4000;

    /**
     * Items offered in one request. With the option "none" it makes 26 options, the most the System One API of
     * TypeSafe accepts in a choice.
     */
    static final int MAX_REQUEST_ITEMS = 25;

    /** The option chosen when no item is worth keeping. */
    static final String NONE = "none";

    private static final String QUESTION_NAME = "ranking";

    /** The characters an option adds to its item: its name. */
    private static final int OPTION_CHARS = optionName(99).length();

    /**
     * @param text what the model is asked about the items
     * @param none the description of the option "none of them"
     */
    record Question(String text, String none) {
    }

    /**
     * @param values the score of each item, from 0 to 1: 0.5 when the model prefers neither the item nor the option
     *        "none"; {@code null} when the ranking failed
     * @param failure why the ranking failed, {@code null} when it did not
     * @param requests the number of requests sent to the decision model
     */
    record Scores(double[] values, Throwable failure, int requests) {

        boolean failed() {
            return values == null;
        }
    }

    /**
     * A request sent to the model, about the items from {@code from} (included) to {@code to} (excluded).
     */
    private record Batch(int from, int to, CompletableFuture<DecisionResponse> response) {
    }

    /**
     * A ranking whose requests are sent.
     */
    static final class Pending {

        private final int items;
        private final List<Batch> batches;

        private Pending(int items, List<Batch> batches) {
            this.items = items;
            this.batches = batches;
        }

        /**
         * Waits for the answers. A question the model refuses to answer scores its items 0.
         */
        Scores await() {
            double[] scores = new double[items];
            for (Batch batch : batches) {
                DecisionResponse response;
                try {
                    response = batch.response().join();
                } catch (CompletionException | CancellationException e) {
                    return new Scores(null, e.getCause() == null ? e : e.getCause(), batches.size());
                }
                if (response.isRefused(QUESTION_NAME)) {
                    continue;
                }
                ChoiceAnswer answer = response.choice(QUESTION_NAME);
                if (answer.probabilities().isEmpty()) {
                    return new Scores(null,
                            new IllegalStateException("the decision model did not report the probability of the options"),
                            batches.size());
                }
                double none = answer.probabilityOf(NONE);
                for (int i = batch.from(); i < batch.to(); i++) {
                    double probability = answer.probabilityOf(optionName(i - batch.from()));
                    scores[i] = probability + none == 0 ? 0 : probability / (probability + none);
                }
            }
            return new Scores(scores, null, batches.size());
        }
    }

    private DecisionRanking() {
    }

    /**
     * Sends the requests ranking the items. The items are spread over as few requests as the limits allow, in batches
     * of about the same size, so that no request compares a single item with the option "none". All the requests are
     * sent before this method returns, so they run concurrently, also with the ones of other rankings.
     *
     * @param context what the model is told about the conversation
     * @param items the description of each item
     */
    static Pending rank(DecisionModel model, String context, Question question, List<String> items) {
        int available = MAX_REQUEST_CHARS - context.length() - question.text().length() - NONE.length()
                - question.none().length();
        int requests = split(items, available, MAX_REQUEST_ITEMS).size();
        int perRequest = requests == 0 ? 0 : (items.size() + requests - 1) / requests;
        List<Batch> batches = new ArrayList<>();
        for (int[] range : split(items, available, perRequest)) {
            batches.add(new Batch(range[0], range[1], send(model, context, question, items, range[0], range[1])));
        }
        return new Pending(items.size(), batches);
    }

    /**
     * @return the ranges of consecutive items, each with at most {@code maxItems} items and {@code maxChars} characters
     *         (a single item may exceed them)
     */
    private static List<int[]> split(List<String> items, int maxChars, int maxItems) {
        List<int[]> ranges = new ArrayList<>();
        int from = 0;
        while (from < items.size()) {
            int chars = OPTION_CHARS + items.get(from).length();
            int to = from + 1;
            while (to < items.size() && to - from < maxItems
                    && chars + OPTION_CHARS + items.get(to).length() <= maxChars) {
                chars += OPTION_CHARS + items.get(to).length();
                to++;
            }
            ranges.add(new int[] { from, to });
            from = to;
        }
        return ranges;
    }

    private static CompletableFuture<DecisionResponse> send(DecisionModel model, String context, Question question,
            List<String> items, int from, int to) {
        ChoiceQuestion.Builder choice = ChoiceQuestion.builder().text(question.text());
        for (int i = from; i < to; i++) {
            choice.option(optionName(i - from), items.get(i));
        }
        choice.option(NONE, question.none());
        try {
            return model.decideAsync(DecisionRequest.builder().input(context).question(QUESTION_NAME, choice.build())
                    .build());
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private static String optionName(int index) {
        return "item_" + (index + 1);
    }

    /**
     * @return the decision model configured for compaction, {@code null} if it is not available
     */
    static DecisionModel model(CompactionModelsConfig config, Instance<DecisionModel> models) {
        Optional<String> name = config.decision().modelName();
        Instance<DecisionModel> candidate = name.isPresent()
                ? models.select(ModelName.Literal.of(name.get()))
                : models.select(Default.Literal.INSTANCE);
        return candidate.isResolvable() ? candidate.get() : null;
    }

    /**
     * @param strategy the identifier of the strategy that needs the model
     * @return the decision model configured for compaction
     * @throws CompactionException if it is not available
     */
    static DecisionModel require(String strategy, CompactionModelsConfig config, Instance<DecisionModel> models) {
        DecisionModel model = model(config, models);
        if (model == null) {
            Optional<String> name = config.decision().modelName();
            throw new CompactionException("The compaction strategy '" + strategy + "' needs a decision model, but "
                    + (name.isPresent() ? "the decision model '" + name.get() + "' is not available"
                            : "no default decision model is available")
                    + ". Add an extension providing decision models, such as quarkus-langchain4j-openai, and either"
                    + " name a model with quarkus.langchain4j.compaction.decision.model-name or make the default one"
                    + " available with quarkus.langchain4j.decision-model.provider");
        }
        return model;
    }

    /**
     * @throws CompactionException if the strategy has no decision model
     */
    static void ensureModel(String strategy, DecisionModel model) {
        if (model == null) {
            throw new CompactionException("The compaction strategy '" + strategy + "' needs a decision model");
        }
    }
}
