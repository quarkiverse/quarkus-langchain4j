package io.quarkiverse.langchain4j.compaction.strategies;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.langchain4j.data.message.ChatMessage;
import io.quarkiverse.langchain4j.compaction.CompactionContext;
import io.quarkiverse.langchain4j.compaction.CompactionInvariants;
import io.quarkiverse.langchain4j.compaction.CompactionMessages;
import io.quarkiverse.langchain4j.compaction.CompactionStrategy;
import io.quarkiverse.langchain4j.compaction.Conversation;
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
     * A step that only adds a pinned message after the system message, as the fact ledger does.
     */
    private static CompactionStrategy pinning(String text) {
        return new CompactionStrategy() {
            @Override
            public List<ChatMessage> compact(Conversation conversation, CompactionContext context) {
                List<Conversation.Segment> segments = new ArrayList<>();
                segments.add(new Conversation.Segment(Conversation.Kind.SUMMARY, List.of(CompactionMessages.pinned(text))));
                segments.addAll(conversation.segments());
                return conversation.assemble(segments);
            }
        };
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
        steps.put("pinning", pinning("the ledger"));
        steps.put(Strategies.ROLLING_SUMMARY,
                new RollingSummaryStrategy(new RollingSummaryStrategy.Options(2, 100), capturing(summarized)));
        steps.put(Strategies.TOKEN_WINDOW, new TokenWindowStrategy());
        Fixtures.TestContext context = Fixtures.context(450);

        List<ChatMessage> view = new PipelineStrategy(steps).compact(history, context);

        // the pinned message stays after the system message, in front of the summary that replaces the old turns
        assertThat(view.get(0)).isEqualTo(Fixtures.SYSTEM);
        assertThat(CompactionMessages.isPinned(view.get(1))).isTrue();
        assertThat(CompactionMessages.text(view.get(1))).contains("the ledger");
        assertThat(CompactionMessages.isSummary(view.get(2))).isTrue();
        assertThat(CompactionMessages.isPinned(view.get(2))).isFalse();
        assertThat(CompactionMessages.text(view.get(2))).contains("the summary");
        // the summarizer never reads it
        for (ChatMessage message : summarized) {
            assertThat(CompactionMessages.isPinned(message)).isFalse();
        }
        assertThat(context.fits(view)).isTrue();
        assertThat(CompactionInvariants.violations(history, view)).isEmpty();
    }

    @Test
    void countsThePinnedMessageInTheBudgetOfTheNextSteps() {
        List<ChatMessage> history = Fixtures.conversation(8);
        Map<String, CompactionStrategy> steps = new LinkedHashMap<>();
        steps.put("pinning", pinning("the ledger " + "x".repeat(400)));
        steps.put(Strategies.TOKEN_WINDOW, new TokenWindowStrategy());
        Fixtures.TestContext context = Fixtures.context(600);

        List<ChatMessage> view = new PipelineStrategy(steps).compact(history, context);

        // the window keeps fewer segments than it would alone, so that the view fits with the pinned message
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
        Fixtures.TestContext probe = Fixtures.context(1);
        Map<String, CompactionStrategy> steps = new LinkedHashMap<>();
        steps.put("pinning", pinning("the ledger " + "x".repeat(400)));
        steps.put(Strategies.TOKEN_WINDOW, new TokenWindowStrategy());
        // room for these messages, not for the pinned one
        Fixtures.TestContext context = Fixtures.context(new TokenBudget(probe.tokens(kept) + 5, 0, 1.0, 1.0));

        List<ChatMessage> view = new PipelineStrategy(steps).compact(history, context);

        assertThat(view).isEqualTo(kept);
        assertThat(context.fits(view)).isTrue();
        boolean noted = false;
        for (String note : context.notes) {
            noted |= note.contains("dropped the pinned messages");
        }
        assertThat(noted).isTrue();
    }

    @Test
    void describesItsSteps() {
        assertThat(pipeline().steps()).containsExactly("tool-output-pruning", "rolling-summary", "token-window");
        assertThat(pipeline().description()).contains("tool-output-pruning");
    }
}
