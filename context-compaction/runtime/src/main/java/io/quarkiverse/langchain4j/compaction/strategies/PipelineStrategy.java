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
 * A step can leave pinned messages in the view (see {@link CompactionMessages#pinned(String)}). The following steps do
 * not receive them: they compact the rest of the view, for a token target lowered by the tokens of the pinned messages,
 * which are then put back after the system messages. Pinned messages give way after the last step: they are dropped
 * when the view fits the target without them, and when it exceeds the usable window with them.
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
            current = apply(step.getValue(), current, context);
            applied.add(step.getKey() + "=" + context.tokens(current));
        }
        context.note(Strategies.PIPELINE, "steps applied (tokens after each): " + applied);
        if (!context.fits(current)) {
            current = withoutPinnedInTheWay(current, context);
        }
        if (!context.fits(current)) {
            context.note(Strategies.PIPELINE, "still above target after all steps");
        }
        return current;
    }

    /**
     * Runs a step on the view without its pinned messages, then puts them back after the system messages.
     */
    private static List<ChatMessage> apply(CompactionStrategy step, List<ChatMessage> view, CompactionContext context) {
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
        List<ChatMessage> compacted = step.compact(rest, new RemainingTarget(context, context.tokens(pinned)));
        int system = 0;
        while (system < compacted.size() && compacted.get(system) instanceof SystemMessage) {
            system++;
        }
        List<ChatMessage> result = new ArrayList<>(compacted.size() + pinned.size());
        result.addAll(compacted.subList(0, system));
        result.addAll(pinned);
        result.addAll(compacted.subList(system, compacted.size()));
        return result;
    }

    /**
     * The target is best effort, so pinned messages stay in a view that is above it for another reason, such as a large
     * output of the current turn. They are dropped when they are that reason, and when the view exceeds the usable window
     * with them: they must not be what makes the call fail.
     *
     * @param view a view that does not fit the target
     */
    private static List<ChatMessage> withoutPinnedInTheWay(List<ChatMessage> view, CompactionContext context) {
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

    public List<String> steps() {
        return List.copyOf(steps.keySet());
    }

    @Override
    public String description() {
        return "Applies " + steps.keySet() + " in order until the history fits";
    }

    /**
     * The context of a step that runs on a view without its pinned messages: the target is what they leave of it. The
     * budget holds nothing else: its window and its trigger are that target.
     */
    private static final class RemainingTarget implements CompactionContext {

        private final CompactionContext context;
        private final TokenBudget budget;

        /**
         * @param pinnedTokens the tokens of the pinned messages
         */
        RemainingTarget(CompactionContext context, int pinnedTokens) {
            this.context = context;
            this.budget = TokenBudget.of(Math.max(1, context.budget().target() - pinnedTokens));
        }

        @Override
        public Object memoryId() {
            return context.memoryId();
        }

        @Override
        public TokenBudget budget() {
            return budget;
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
    }
}
