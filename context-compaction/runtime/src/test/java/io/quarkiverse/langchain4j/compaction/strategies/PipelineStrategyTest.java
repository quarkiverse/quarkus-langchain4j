package io.quarkiverse.langchain4j.compaction.strategies;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.langchain4j.data.message.ChatMessage;
import io.quarkiverse.langchain4j.compaction.CompactionInvariants;
import io.quarkiverse.langchain4j.compaction.CompactionMessages;
import io.quarkiverse.langchain4j.compaction.CompactionStrategy;
import io.quarkiverse.langchain4j.compaction.Fixtures;
import io.quarkiverse.langchain4j.compaction.Summarizer;
import io.quarkiverse.langchain4j.compaction.TokenBudget;
import io.quarkiverse.langchain4j.compaction.runtime.InMemoryToolOutputArchive;

class PipelineStrategyTest {

    private final Fixtures.RecordingSummarizer summarizer = new Fixtures.RecordingSummarizer();
    private final List<String> ran = new ArrayList<>();

    /** wraps a step to record that it ran */
    private CompactionStrategy recorded(String id, CompactionStrategy step) {
        return (messages, context) -> {
            ran.add(id);
            return step.compact(messages, context);
        };
    }

    private PipelineStrategy pipeline() {
        Map<String, CompactionStrategy> steps = new LinkedHashMap<>();
        steps.put("tool-output-pruning", recorded("tool-output-pruning", new ToolOutputPruningStrategy(
                new ToolOutputPruningStrategy.Options(1, 200, 30), new InMemoryToolOutputArchive())));
        steps.put("rolling-summary", recorded("rolling-summary",
                new RollingSummaryStrategy(new RollingSummaryStrategy.Options(2, 100), summarizer)));
        steps.put("token-window", recorded("token-window", new TokenWindowStrategy()));
        return new PipelineStrategy(steps);
    }

    @Test
    void stopsAsSoonAsItFits() {
        List<ChatMessage> history = Fixtures.conversation(8);
        // generous budget: pruning tool outputs is enough, no summary needed
        Fixtures.TestContext context = Fixtures.context(700);
        List<ChatMessage> view = pipeline().compact(history, context);
        assertThat(ran).containsExactly("tool-output-pruning");
        assertThat(summarizer.calls).isEmpty();
        assertThat(context.fits(view)).isTrue();
        assertThat(context.notes).anyMatch(n -> n.startsWith("pipeline") && n.contains("tool-output-pruning"));
    }

    @Test
    void runsTheNextStepsWhenNeeded() {
        Fixtures.TestContext context = Fixtures.context(150);
        List<ChatMessage> view = pipeline().compact(Fixtures.conversation(8), context);
        assertThat(ran).containsExactly("tool-output-pruning", "rolling-summary", "token-window");
        assertThat(context.fits(view)).isTrue();
    }

    @Test
    void doesNothingWhenTheHistoryAlreadyFits() {
        List<ChatMessage> history = Fixtures.conversation(2);
        assertThat(pipeline().compact(history, Fixtures.context(100_000))).isEqualTo(history);
        assertThat(ran).isEmpty();
    }

    @Test
    void reportsWhenNoStepIsEnough() {
        Map<String, CompactionStrategy> steps = new LinkedHashMap<>();
        steps.put("duplicate-collapse", new DuplicateCollapseStrategy());
        Fixtures.TestContext context = Fixtures.context(10);
        new PipelineStrategy(steps).compact(Fixtures.conversation(4), context);
        assertThat(context.notes).anyMatch(n -> n.contains("still above target after all steps"));
    }

    /**
     * @param summarized receives the messages given to the summarizer
     */
    private static Summarizer capturing(List<ChatMessage> summarized) {
        return new Summarizer() {
            @Override
            public String summarize(String previousSummary, List<ChatMessage> messages, int maxWords) {
                summarized.addAll(messages);
                return "the summary";
            }
        };
    }

    @Test
    void keepsThePinnedMessageOfAStepThroughTheNextSteps() {
        List<ChatMessage> history = Fixtures.conversation(8);
        List<ChatMessage> summarized = new ArrayList<>();
        Map<String, CompactionStrategy> steps = new LinkedHashMap<>();
        steps.put("pinning", Fixtures.pinning("the facts"));
        steps.put(Strategies.ROLLING_SUMMARY,
                new RollingSummaryStrategy(new RollingSummaryStrategy.Options(2, 100), capturing(summarized)));
        steps.put(Strategies.TOKEN_WINDOW, new TokenWindowStrategy());
        Fixtures.TestContext context = Fixtures.context(450);

        List<ChatMessage> view = new PipelineStrategy(steps).compact(history, context);

        // the pinned message stays after the system message, in front of the summary that replaces the old turns
        assertThat(view.get(0)).isEqualTo(Fixtures.SYSTEM);
        assertThat(CompactionMessages.isPinned(view.get(1))).isTrue();
        assertThat(CompactionMessages.text(view.get(1))).contains("the facts");
        assertThat(CompactionMessages.isSummary(view.get(2))).isTrue();
        assertThat(CompactionMessages.isPinned(view.get(2))).isFalse();
        assertThat(CompactionMessages.text(view.get(2))).contains("the summary");
        // the summarizer did not read it
        assertThat(summarized).isNotEmpty();
        for (ChatMessage message : summarized) {
            assertThat(CompactionMessages.isPinned(message)).isFalse();
        }
        assertThat(context.fits(view)).isTrue();
        assertThat(CompactionInvariants.violations(history, view)).isEmpty();
    }

    @Test
    void countsThePinnedMessageInTheTargetOfTheNextSteps() {
        List<ChatMessage> history = Fixtures.conversation(8);
        Map<String, CompactionStrategy> steps = new LinkedHashMap<>();
        steps.put("pinning", Fixtures.pinning("the facts " + "x".repeat(400)));
        steps.put(Strategies.TOKEN_WINDOW, new TokenWindowStrategy());
        Fixtures.TestContext context = Fixtures.context(600);

        List<ChatMessage> view = new PipelineStrategy(steps).compact(history, context);

        // the window keeps fewer segments than it does alone, so the view fits with the pinned message
        assertThat(CompactionMessages.isPinned(view.get(1))).isTrue();
        assertThat(context.fits(view)).isTrue();
        List<ChatMessage> alone = new TokenWindowStrategy().compact(history, Fixtures.context(600));
        assertThat(view.size() - 1).isLessThan(alone.size());
    }

    @Test
    void dropsThePinnedMessageWhenItKeepsTheViewAboveTheTarget() {
        List<ChatMessage> history = Fixtures.conversation(8);
        // what a token window always keeps: the latest user message and the last segment
        List<ChatMessage> kept = List.of(Fixtures.SYSTEM, history.get(history.size() - 2), history.getLast());
        Map<String, CompactionStrategy> steps = new LinkedHashMap<>();
        steps.put("pinning", Fixtures.pinning("the facts " + "x".repeat(400)));
        steps.put(Strategies.TOKEN_WINDOW, new TokenWindowStrategy());
        // room for these messages, not for the pinned one
        Fixtures.TestContext context = Fixtures.context(Fixtures.context(1).tokens(kept) + 5);

        List<ChatMessage> view = new PipelineStrategy(steps).compact(history, context);

        assertThat(view).isEqualTo(kept);
        assertThat(context.notes).contains("pipeline: dropped the pinned messages: the view does not fit with them");
    }

    @Test
    void keepsThePinnedMessageOfAViewAboveTheTargetUnlessItExceedsTheWindow() {
        List<ChatMessage> history = Fixtures.conversation(8);
        // the smallest view of a token window is above the target: the target is best effort
        List<ChatMessage> kept = List.of(Fixtures.SYSTEM, history.get(history.size() - 2), history.getLast());
        List<ChatMessage> withPinned = List.of(Fixtures.SYSTEM, CompactionMessages.pinned("the facts"),
                history.get(history.size() - 2), history.getLast());
        Fixtures.TestContext probe = Fixtures.context(1);
        int window = probe.tokens(withPinned);
        double targetRatio = (probe.tokens(kept) - 1.0) / window;
        Map<String, CompactionStrategy> steps = new LinkedHashMap<>();
        steps.put("pinning", Fixtures.pinning("the facts"));
        steps.put(Strategies.TOKEN_WINDOW, new TokenWindowStrategy());

        Fixtures.TestContext fitsTheWindow = Fixtures.context(new TokenBudget(window, 0, 1.0, targetRatio));
        assertThat(new PipelineStrategy(steps).compact(history, fitsTheWindow)).isEqualTo(withPinned);

        Fixtures.TestContext exceedsTheWindow = Fixtures.context(new TokenBudget(window, 1, 1.0, targetRatio));
        assertThat(new PipelineStrategy(steps).compact(history, exceedsTheWindow)).isEqualTo(kept);
    }

    @Test
    void describesItsSteps() {
        assertThat(pipeline().steps()).containsExactly("tool-output-pruning", "rolling-summary", "token-window");
        assertThat(pipeline().description()).contains("tool-output-pruning");
    }
}
