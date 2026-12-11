package io.quarkiverse.langchain4j.compaction.strategies;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import io.quarkiverse.langchain4j.compaction.CompactionContext;
import io.quarkiverse.langchain4j.compaction.CompactionMessages;
import io.quarkiverse.langchain4j.compaction.CompactionStrategy;
import io.quarkiverse.langchain4j.compaction.Conversation;
import io.quarkiverse.langchain4j.compaction.TokenBudget;
import io.quarkiverse.langchain4j.compaction.TokenCounter;
import io.quarkiverse.langchain4j.compaction.runtime.CompactionConfig;
import io.smallrye.common.annotation.Experimental;
import io.smallrye.common.annotation.Identifier;

/**
 * Applies strategies in order, cheapest first, and stops as soon as the history fits the target.
 * <p>
 * The default pipeline prunes old tool outputs, collapses repeated tool calls, summarizes old turns, and finally
 * applies a token window as a hard guarantee.
 * <p>
 * A step can leave a pinned message in the view (see {@link CompactionMessages#pinned(String)}), as {@code fact-ledger}
 * does. The next steps do not see it: they run on the rest of the view, with a token target reduced by the tokens of
 * the pinned message, which is then put back after the system messages. If the view still exceeds the target after the
 * last step because of the pinned message, or exceeds the context window with it, the pinned message is dropped.
 */
@Singleton
@Identifier(Strategies.PIPELINE)
@Experimental("This feature is experimental and the API is subject to change")
public class PipelineStrategy implements CompactionStrategy {

    private final Map<String, CompactionStrategy> steps;

    @Inject
    public PipelineStrategy(CompactionConfig config, StrategyFactory factory) {
        this(factory.buildPipelineSteps(config.defaultProfile()));
    }

    public PipelineStrategy(Map<String, CompactionStrategy> steps) {
        this.steps = new LinkedHashMap<>(steps);
    }

    @Override
    public List<ChatMessage> compact(Conversation conversation, CompactionContext context) {
        List<ChatMessage> current = conversation.toMessages();
        List<String> applied = new ArrayList<>();
        for (Map.Entry<String, CompactionStrategy> step : steps.entrySet()) {
            if (context.fits(current)) {
                break;
            }
            current = aroundPinned(step.getValue(), current, context);
            applied.add(step.getKey() + "=" + context.tokens(current));
        }
        context.note(Strategies.PIPELINE, "steps applied (tokens after each): " + applied);
        if (!context.fits(current)) {
            current = withoutPinnedIfTheyAreInTheWay(current, context);
        }
        if (!context.fits(current)) {
            context.note(Strategies.PIPELINE, "still above target after all steps");
        }
        return current;
    }

    /**
     * Pinned messages give way when they are what keeps the view above the target, or above the context window.
     */
    private static List<ChatMessage> withoutPinnedIfTheyAreInTheWay(List<ChatMessage> view, CompactionContext context) {
        List<ChatMessage> rest = new ArrayList<>(view.size());
        for (ChatMessage message : view) {
            if (!CompactionMessages.isPinned(message)) {
                rest.add(message);
            }
        }
        if (rest.size() == view.size()
                || !context.fits(rest) && context.tokens(view) <= context.budget().usable()) {
            return view;
        }
        context.note(Strategies.PIPELINE, "dropped the pinned messages: the view does not fit with them");
        return rest;
    }

    /**
     * Runs a step on the view without its pinned messages, and puts them back after the system messages.
     */
    private static List<ChatMessage> aroundPinned(CompactionStrategy step, List<ChatMessage> view,
            CompactionContext context) {
        List<ChatMessage> pinned = new ArrayList<>();
        List<ChatMessage> rest = new ArrayList<>(view.size());
        for (ChatMessage message : view) {
            if (CompactionMessages.isPinned(message)) {
                pinned.add(message);
            } else {
                rest.add(message);
            }
        }
        if (pinned.isEmpty()) {
            return step.compact(view, context);
        }
        List<ChatMessage> compacted = step.compact(rest, reserving(context, context.tokens(pinned)));
        List<ChatMessage> result = new ArrayList<>(compacted.size() + pinned.size());
        int first = 0;
        while (first < compacted.size() && compacted.get(first) instanceof SystemMessage) {
            result.add(compacted.get(first++));
        }
        result.addAll(pinned);
        result.addAll(compacted.subList(first, compacted.size()));
        return result;
    }

    /**
     * @return the context, with a token target lowered by at least the given number of tokens
     */
    private static CompactionContext reserving(CompactionContext context, int tokens) {
        TokenBudget budget = context.budget();
        // target = (window - reserved) * target ratio: reserve what lowers it by the tokens
        int reserved = budget.reservedForCompletion() + (int) Math.ceil(tokens / budget.targetRatio());
        TokenBudget lowered = new TokenBudget(budget.contextWindow(), Math.min(reserved, budget.contextWindow() - 1),
                budget.triggerRatio(), budget.targetRatio());
        return new CompactionContext() {
            @Override
            public Object memoryId() {
                return context.memoryId();
            }

            @Override
            public TokenBudget budget() {
                return lowered;
            }

            @Override
            public TokenCounter tokenCounter() {
                return context.tokenCounter();
            }

            @Override
            public Optional<Instant> timestamp(ChatMessage message) {
                return context.timestamp(message);
            }

            @Override
            public Instant now() {
                return context.now();
            }

            @Override
            public Map<String, Object> state(String owner) {
                return context.state(owner);
            }

            @Override
            public void note(String owner, String note) {
                context.note(owner, note);
            }

            @Override
            public void degraded(String owner, String reason) {
                context.degraded(owner, reason);
            }
        };
    }

    public List<String> steps() {
        return List.copyOf(steps.keySet());
    }

    @Override
    public String description() {
        return "Applies " + steps.keySet() + " in order until the history fits";
    }
}
