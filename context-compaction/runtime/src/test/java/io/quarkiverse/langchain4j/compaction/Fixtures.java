package io.quarkiverse.langchain4j.compaction;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.decision.DecisionModel;
import dev.langchain4j.model.decision.request.ChoiceQuestion;
import dev.langchain4j.model.decision.request.DecisionRequest;
import dev.langchain4j.model.decision.request.Question;
import dev.langchain4j.model.decision.response.ChoiceAnswer;
import dev.langchain4j.model.decision.response.DecisionResponse;
import dev.langchain4j.model.decision.response.RefusalAnswer;
import io.quarkiverse.langchain4j.compaction.runtime.TokenCounterProducer;

public final class Fixtures {

    public static final SystemMessage SYSTEM = SystemMessage.from("You are a support agent for ACME.");

    private Fixtures() {
    }

    /**
     * A support conversation: each turn is a user question, a tool exchange with a large output (every other turn)
     * and an answer.
     */
    public static List<ChatMessage> conversation(int turns) {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(SYSTEM);
        for (int i = 0; i < turns; i++) {
            messages.add(UserMessage.from("Question " + i + ": what is the status of order " + (1000 + i) + "?"));
            if (i % 2 == 0) {
                ToolExecutionRequest request = ToolExecutionRequest.builder().id("call-" + i).name("lookupOrder")
                        .arguments("{\"order\":" + (1000 + i) + "}").build();
                messages.add(AiMessage.from(request));
                messages.add(ToolExecutionResultMessage.from(request, "order " + (1000 + i) + " shipped. "
                        + "x".repeat(800)));
            }
            messages.add(AiMessage.from("Order " + (1000 + i) + " has shipped and arrives on day " + i + "."));
        }
        return messages;
    }

    public static ToolExecutionRequest request(String id, String name, String args) {
        return ToolExecutionRequest.builder().id(id).name(name).arguments(args).build();
    }

    public static TestContext context(int contextWindow) {
        return context(new TokenBudget(contextWindow, 0, 1.0, 1.0));
    }

    public static TestContext context(TokenBudget budget) {
        return new TestContext(budget);
    }

    public static final class TestContext implements CompactionContext {
        private final TokenBudget budget;
        private final TokenCounter counter = new TokenCounterProducer.HeuristicTokenCounter();
        private final Map<String, Map<String, Object>> state = new HashMap<>();
        public final List<String> notes = new ArrayList<>();
        public final Map<ChatMessage, Instant> timestamps = new IdentityHashMap<>();
        public Instant now = Instant.parse("2026-10-20T12:00:00Z");

        TestContext(TokenBudget budget) {
            this.budget = budget;
        }

        @Override
        public Object memoryId() {
            return "test";
        }

        @Override
        public TokenBudget budget() {
            return budget;
        }

        @Override
        public TokenCounter tokenCounter() {
            return counter;
        }

        @Override
        public Optional<Instant> timestamp(ChatMessage message) {
            return Optional.ofNullable(timestamps.get(message));
        }

        @Override
        public Instant now() {
            return now;
        }

        @Override
        public Map<String, Object> state(String owner) {
            return state.computeIfAbsent(owner, k -> new HashMap<>());
        }

        @Override
        public void note(String owner, String note) {
            notes.add(owner + ": " + note);
        }

        public boolean degraded;

        @Override
        public void degraded(String owner, String reason) {
            note(owner, reason);
            degraded = true;
        }
    }

    /**
     * A summarizer that records its calls and returns a deterministic summary.
     */
    public static final class RecordingSummarizer implements Summarizer {
        public final List<Integer> calls = new ArrayList<>();
        public final List<String> previous = new ArrayList<>();

        @Override
        public String summarize(String previousSummary, List<ChatMessage> messages, int maxWords) {
            calls.add(messages.size());
            previous.add(previousSummary);
            return (previousSummary == null ? "" : previousSummary + " + ") + messages.size() + " messages";
        }
    }

    /**
     * A decision model that records its requests and scores the items a choice question offers from the markers they
     * contain: the highest probability of its markers, 0 when an item has none.
     */
    public static final class RecordingDecisionModel implements DecisionModel {
        public final List<DecisionRequest> requests = new ArrayList<>();
        /** the number of next calls that fail */
        public int failures;
        /** the answers only name the chosen option */
        public boolean withoutProbabilities;
        private final Map<String, Double> markers = new LinkedHashMap<>();
        private final List<String> refused = new ArrayList<>();

        /**
         * @param probability the score of an item containing the marker, lower than 1
         */
        public RecordingDecisionModel yes(String marker, double probability) {
            markers.put(marker, probability);
            return this;
        }

        /**
         * The questions offering an item that contains the marker are refused.
         */
        public RecordingDecisionModel refusing(String marker) {
            refused.add(marker);
            return this;
        }

        /**
         * @return the options of the choice question of a recorded request, the option "none" included
         */
        public Map<String, String> options(int request) {
            return ((ChoiceQuestion) requests.get(request).questions().values().iterator().next()).options();
        }

        @Override
        public DecisionResponse doDecide(DecisionRequest request) {
            requests.add(request);
            if (failures > 0) {
                failures--;
                throw new IllegalStateException("decision model unavailable");
            }
            DecisionResponse.Builder response = DecisionResponse.builder();
            for (Map.Entry<String, Question> question : request.questions().entrySet()) {
                // the odds of every item against the option "none", so that the score of an item, its probability over
                // the sum of its probability and the one of "none", is the probability of its marker
                Map<String, Double> odds = new LinkedHashMap<>();
                boolean refuse = false;
                double total = 0;
                String chosen = null;
                for (Map.Entry<String, String> option : ((ChoiceQuestion) question.getValue()).options().entrySet()) {
                    double probability = 0;
                    for (Map.Entry<String, Double> marker : markers.entrySet()) {
                        if (option.getValue().contains(marker.getKey())) {
                            probability = Math.max(probability, marker.getValue());
                        }
                    }
                    boolean none = option.getKey().equals("none");
                    refuse |= !none && containsAny(option.getValue(), refused);
                    double value = none ? 1 : probability / (1 - probability);
                    odds.put(option.getKey(), value);
                    total += value;
                    if (chosen == null || value > odds.get(chosen)) {
                        chosen = option.getKey();
                    }
                }
                if (refuse) {
                    response.answer(question.getKey(), RefusalAnswer.of());
                    continue;
                }
                ChoiceAnswer.Builder answer = ChoiceAnswer.builder().value(chosen);
                for (Map.Entry<String, Double> option : odds.entrySet()) {
                    if (!withoutProbabilities) {
                        answer.probability(option.getKey(), option.getValue() / total);
                    }
                }
                response.answer(question.getKey(), answer.build());
            }
            return response.build();
        }

        @Override
        public CompletableFuture<DecisionResponse> doDecideAsync(DecisionRequest request) {
            try {
                return CompletableFuture.completedFuture(doDecide(request));
            } catch (RuntimeException e) {
                return CompletableFuture.failedFuture(e);
            }
        }

        private static boolean containsAny(String text, List<String> markers) {
            for (String marker : markers) {
                if (text.contains(marker)) {
                    return true;
                }
            }
            return false;
        }
    }
}
