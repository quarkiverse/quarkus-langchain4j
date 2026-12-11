package io.quarkiverse.langchain4j.compaction.strategies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.decision.request.TextInput;
import io.quarkiverse.langchain4j.compaction.CompactionException;
import io.quarkiverse.langchain4j.compaction.CompactionInvariants;
import io.quarkiverse.langchain4j.compaction.CompactionMessages;
import io.quarkiverse.langchain4j.compaction.Fixtures;
import io.quarkiverse.langchain4j.compaction.TokenBudget;
import io.quarkiverse.langchain4j.compaction.ToolOutputArchive;
import io.quarkiverse.langchain4j.compaction.runtime.InMemoryToolOutputArchive;

class FactLedgerStrategyTest {

    private static final String LATEST = "v4.18.1 deployed at 14:02 by ci-bot, commit 7c0de55";
    private static final String PREVIOUS = "v4.18.0 deployed at 09:10 by ci-bot, commit 1a2b3c4";
    private static final String ON_CALL = "Escalate to the card vault team. On call: Aiko Tanaka.";

    /** two lines worth keeping, then lines nobody needs; every line is a unit of its own */
    private static final String DEPLOYMENTS = LATEST + "\n" + PREVIOUS + "\n" + filler("deployment history entry", 6);
    private static final String RUNBOOK = ON_CALL + "\n" + filler("general advice of the runbook", 6);

    private final ToolOutputArchive archive = new InMemoryToolOutputArchive();
    private final Fixtures.RecordingDecisionModel model = new Fixtures.RecordingDecisionModel();

    /** keeps the last 2 turns, prunes the outputs of 200 characters or more, with 60 characters per output */
    private FactLedgerStrategy strategy() {
        return new FactLedgerStrategy(new FactLedgerStrategy.Options(2, 200, 60, false), archive, model);
    }

    private static String filler(String text, int lines) {
        StringBuilder filler = new StringBuilder();
        for (int i = 0; i < lines; i++) {
            filler.append(i == 0 ? "" : "\n").append(text).append(" number ").append(i).append(", nothing to see here");
        }
        return filler.toString();
    }

    private static void turn(List<ChatMessage> history, String request, String id, String tool, String arguments,
            String output, String reply) {
        history.add(UserMessage.from(request));
        history.add(AiMessage.from(Fixtures.request(id, tool, arguments)));
        history.add(ToolExecutionResultMessage.from(id, tool, output));
        if (reply != null) {
            history.add(AiMessage.from(reply));
        }
    }

    private static void smallTalk(List<ChatMessage> history) {
        history.add(UserMessage.from("thanks"));
        history.add(AiMessage.from("You are welcome."));
        history.add(UserMessage.from("bye"));
        history.add(AiMessage.from("Bye."));
    }

    /** two old turns with a tool output each, and two recent turns */
    private static List<ChatMessage> history() {
        List<ChatMessage> history = new ArrayList<>();
        history.add(Fixtures.SYSTEM);
        turn(history, "Payments are failing, find the cause.", "c1", "listDeployments", "{\"service\":\"payments\"}",
                DEPLOYMENTS, "The last deployment is v4.18.1, at 14:02.");
        turn(history, "Check the runbook.", "c2", "readRunbook", "{\"name\":\"vault\"}", RUNBOOK,
                "The runbook says to escalate to the card vault team.");
        smallTalk(history);
        return history;
    }

    private static ToolExecutionResultMessage output(List<ChatMessage> messages, String id) {
        for (ChatMessage message : messages) {
            if (message instanceof ToolExecutionResultMessage result && id.equals(result.id())) {
                return result;
            }
        }
        throw new IllegalStateException("no output " + id);
    }

    private static String ledger(List<ChatMessage> view) {
        assertThat(CompactionMessages.isPinned(view.get(1))).as("the ledger follows the system message").isTrue();
        return CompactionMessages.text(view.get(1));
    }

    /** the ledger of the history with the given details of the deployments and of the runbook */
    private static ChatMessage ledgerWith(String deployments, String runbook) {
        return CompactionMessages.pinned(FactLedgerStrategy.LEDGER_HEADER
                + (deployments == null ? "" : "\n- listDeployments {\"service\":\"payments\"}: " + deployments)
                + (runbook == null ? "" : "\n- readRunbook {\"name\":\"vault\"}: " + runbook));
    }

    private static boolean hasNote(Fixtures.TestContext context, String text) {
        for (String note : context.notes) {
            if (note.contains(text)) {
                return true;
            }
        }
        return false;
    }

    @Test
    void keepsTheBestDetailsOfThePrunedOutputsInALedger() {
        model.yes("7c0de55", 0.9).yes("Aiko Tanaka", 0.8).yes("1a2b3c4", 0.3);
        List<ChatMessage> history = history();
        Fixtures.TestContext context = Fixtures.context(100_000);

        List<ChatMessage> view = strategy().compact(history, context);

        // 120 characters for two outputs: the best detail of each fits, the third one does not
        assertThat(ledger(view)).contains(FactLedgerStrategy.LEDGER_HEADER + "\n"
                + "- listDeployments {\"service\":\"payments\"}: " + LATEST + "\n"
                + "- readRunbook {\"name\":\"vault\"}: " + ON_CALL)
                .doesNotContain("1a2b3c4").doesNotContain("nothing to see here");
        assertThat(output(view, "c1").text())
                .isEqualTo("[Output of listDeployments pruned (" + DEPLOYMENTS.length() + " chars).]");
        assertThat(CompactionMessages.kind(output(view, "c2"))).isEqualTo(CompactionMessages.KIND_PRUNED);
        assertThat(archive.get("test", "c1")).hasValue(DEPLOYMENTS);
        assertThat(view).hasSize(history.size() + 1);
        assertThat(CompactionInvariants.violations(history, view)).isEmpty();
        assertThat(hasNote(context, "ranked the details of 2 tool outputs (2 decision requests)")).isTrue();
        assertThat(hasNote(context, "pruned 2 tool outputs")).isTrue();
        assertThat(hasNote(context, "kept 2 of their details in the ledger")).isTrue();
    }

    @Test
    void takesAtMostAQuarterOfTheTokenTarget() {
        model.yes("7c0de55", 0.9).yes("Aiko Tanaka", 0.8);
        Fixtures.TestContext probe = Fixtures.context(1);
        // a quarter of the target holds the ledger with the best detail, not with the two best ones
        int target = 4 * probe.tokens(List.of(ledgerWith(LATEST, null))) + 3;
        Fixtures.TestContext context = Fixtures.context(new TokenBudget(target, 0, 1.0, 1.0));

        List<ChatMessage> view = strategy().compact(history(), context);

        assertThat(view.get(1)).isEqualTo(ledgerWith(LATEST, null));
        assertThat(context.tokens(List.of(view.get(1)))).isLessThanOrEqualTo(context.budget().target() / 4);
    }

    @Test
    void neverMakesTheViewExceedTheContextWindow() {
        model.yes("7c0de55", 0.9).yes("Aiko Tanaka", 0.8);
        // a long conversation: what is left of the window, not the share of the target, limits the ledger
        List<ChatMessage> history = history();
        for (int i = 0; i < 30; i++) {
            history.add(UserMessage.from("One more question, number " + i + ", about something else."));
            history.add(AiMessage.from("Here is the answer to the question number " + i + "."));
        }
        Fixtures.TestContext generous = Fixtures.context(100_000);
        List<ChatMessage> full = strategy().compact(history, generous);
        int withoutLedger = generous.tokens(full) - generous.tokens(List.of(full.get(1)));
        // the window holds the view and the ledger with the best detail, not with the two best ones
        int window = withoutLedger + generous.tokens(List.of(ledgerWith(LATEST, null))) + 3;
        Fixtures.TestContext context = Fixtures.context(new TokenBudget(window, 0, 1.0, 1.0));

        List<ChatMessage> view = new FactLedgerStrategy(new FactLedgerStrategy.Options(2, 200, 60, false),
                new InMemoryToolOutputArchive(), model).compact(history, context);

        assertThat(full.get(1)).isEqualTo(ledgerWith(LATEST, ON_CALL));
        assertThat(view.get(1)).isEqualTo(ledgerWith(LATEST, null));
        assertThat(context.tokens(view)).isLessThanOrEqualTo(context.budget().usable());
    }

    @Test
    void letsAnOutputTakeTheRoomOfAnother() {
        model.yes("7c0de55", 0.9).yes("1a2b3c4", 0.8).yes("Aiko Tanaka", 0.3);

        List<ChatMessage> view = strategy().compact(history(), Fixtures.context(100_000));

        // both deployments take 102 of the 120 characters, and the runbook gets no line
        assertThat(ledger(view)).contains("- listDeployments {\"service\":\"payments\"}: " + LATEST + " " + PREVIOUS)
                .doesNotContain("readRunbook");
    }

    @Test
    void showsTheModelTheUnitsOfAnOutputAndItsTurn() {
        strategy().compact(history(), Fixtures.context(100_000));

        assertThat(model.requests).hasSize(2);
        assertThat(((TextInput) model.requests.get(1).input()).text())
                .isEqualTo("Goal of the conversation: Payments are failing, find the cause.\n"
                        + "User request: Check the runbook.\n"
                        + "Tool call: readRunbook {\"name\":\"vault\"}\n"
                        + "Assistant reply: The runbook says to escalate to the card vault team.");
        assertThat(model.options(1)).hasSize(8).containsEntry("item_1", ON_CALL)
                .containsEntry("item_2", "general advice of the runbook number 0, nothing to see here");
    }

    @Test
    void ranksAnOutputOnce() {
        model.yes("7c0de55", 0.9);
        List<ChatMessage> history = history();
        Fixtures.TestContext context = Fixtures.context(100_000);
        FactLedgerStrategy strategy = strategy();

        List<ChatMessage> first = strategy.compact(history, context);
        history.add(UserMessage.from("one more thing"));
        history.add(AiMessage.from("Yes?"));
        List<ChatMessage> second = strategy.compact(history, context);

        assertThat(model.requests).hasSize(2);
        assertThat(ledger(second)).isEqualTo(ledger(first));
    }

    @Test
    void listsOnceADetailOfATwoCallsWithTheSameOutput() {
        model.yes("Aiko Tanaka", 0.9);
        List<ChatMessage> history = new ArrayList<>();
        history.add(Fixtures.SYSTEM);
        turn(history, "Check the runbook.", "c1", "readRunbook", "{\"name\":\"vault\"}", RUNBOOK,
                "The runbook says to escalate.");
        turn(history, "Read it again.", "c2", "readRunbook", "{\"name\":\"vault\"}", RUNBOOK,
                "It still says to escalate.");
        smallTalk(history);

        List<ChatMessage> view = strategy().compact(history, Fixtures.context(100_000));

        assertThat(ledger(view)).containsOnlyOnce("Aiko Tanaka").containsOnlyOnce("readRunbook");
    }

    @Test
    void keepsAPreviewOfAnOutputWhoseTurnHasNoReply() {
        model.yes("Aiko Tanaka", 0.9);
        List<ChatMessage> history = new ArrayList<>();
        history.add(Fixtures.SYSTEM);
        turn(history, "Payments are failing, find the cause.", "c1", "listDeployments", "{}", DEPLOYMENTS, null);
        turn(history, "Check the runbook.", "c2", "readRunbook", "{\"name\":\"vault\"}", RUNBOOK,
                "The runbook says to escalate.");
        smallTalk(history);

        List<ChatMessage> view = strategy().compact(history, Fixtures.context(100_000));

        // nothing to judge the deployments against: no request, and the stub previews the output
        assertThat(model.requests).hasSize(1);
        assertThat(output(view, "c1").text()).isEqualTo("[Output of listDeployments pruned (" + DEPLOYMENTS.length()
                + " chars). Preview: " + DEPLOYMENTS.substring(0, 60).replace('\n', ' ') + "...]");
        assertThat(ledger(view)).contains("Aiko Tanaka").doesNotContain("listDeployments");
    }

    @Test
    void keepsAPreviewWhenTheRankingFailsAndRanksAgainLater() {
        model.yes("7c0de55", 0.9).yes("Aiko Tanaka", 0.8);
        model.failures = 1;
        List<ChatMessage> history = history();
        Fixtures.TestContext context = Fixtures.context(100_000);
        FactLedgerStrategy strategy = strategy();

        List<ChatMessage> first = strategy.compact(history, context);

        assertThat(output(first, "c1").text()).contains("Preview: " + LATEST);
        assertThat(ledger(first)).contains("Aiko Tanaka").doesNotContain("7c0de55");
        assertThat(hasNote(context, "ranking failed for 1 tool outputs (decision model unavailable), used a preview"))
                .isTrue();
        assertThat(context.degraded).isFalse();
        assertThat(CompactionInvariants.violations(history, first)).isEmpty();

        List<ChatMessage> second = strategy.compact(history, context);

        // the deployments are ranked by the second compaction, the runbook is not ranked again
        assertThat(model.requests).hasSize(3);
        assertThat(ledger(second)).contains("7c0de55").contains("Aiko Tanaka");
        assertThat(output(second, "c1").text()).doesNotContain("Preview");
    }

    @Test
    void keepsTheOutputsWhenTheLedgerWouldNotBeShorter() {
        model.yes("short", 0.9);
        List<ChatMessage> history = new ArrayList<>();
        history.add(Fixtures.SYSTEM);
        // the stub and the ledger, with the arguments of the call, take more room than this output
        turn(history, "Run the check.", "c1", "check", "{\"target\":\"" + "a".repeat(150) + "\"}",
                "short result " + "b".repeat(190), "Checked.");
        smallTalk(history);
        Fixtures.TestContext context = Fixtures.context(100_000);

        List<ChatMessage> view = new FactLedgerStrategy(new FactLedgerStrategy.Options(2, 200, 250, false), archive,
                model).compact(history, context);

        assertThat(view).isEqualTo(history);
        assertThat(hasNote(context, "their ledger would not be shorter")).isTrue();
    }

    @Test
    void asksNothingWhenNoOutputIsOldEnough() {
        List<ChatMessage> history = history().subList(0, 9);

        assertThat(strategy().compact(history, Fixtures.context(100_000))).isEqualTo(history);
        assertThat(model.requests).isEmpty();
    }

    @Test
    void needsADecisionModel() {
        FactLedgerStrategy strategy = new FactLedgerStrategy(new FactLedgerStrategy.Options(2, 200, 60, false), archive,
                null);
        try {
            strategy.compact(history(), Fixtures.context(100_000));
            fail("a strategy without decision model must not compact");
        } catch (CompactionException e) {
            assertThat(e).hasMessageContaining("'fact-ledger' needs a decision model");
        }
    }

    @Test
    void cutsAnOutputIntoUnits() {
        // lines are packed together up to the limit
        assertThat(FactLedgerStrategy.chunk("one\ntwo\nthree four five", 12)).containsExactly("one two", "three four",
                "five");
        // a longer line is cut after a comma, a semicolon or a space
        assertThat(FactLedgerStrategy.chunk("\"commit\": \"7c0de55\", \"version\": \"v4.18.1\"", 25))
                .containsExactly("\"commit\": \"7c0de55\",", "\"version\": \"v4.18.1\"");
        assertThat(FactLedgerStrategy.chunk("x".repeat(25), 10)).containsExactly("x".repeat(10), "x".repeat(10),
                "x".repeat(5));
    }
}
