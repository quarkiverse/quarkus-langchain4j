package io.quarkiverse.langchain4j.compaction.strategies;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.jboss.logging.Logger;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.decision.DecisionModel;
import io.quarkiverse.langchain4j.compaction.ArchivedToolOutputs;
import io.quarkiverse.langchain4j.compaction.CompactionContext;
import io.quarkiverse.langchain4j.compaction.CompactionMessages;
import io.quarkiverse.langchain4j.compaction.CompactionStrategy;
import io.quarkiverse.langchain4j.compaction.Conversation;
import io.quarkiverse.langchain4j.compaction.ToolOutputArchive;
import io.quarkiverse.langchain4j.compaction.runtime.CompactionConfig;
import io.quarkiverse.langchain4j.compaction.runtime.CompactionModelsConfig;
import io.smallrye.common.annotation.Experimental;
import io.smallrye.common.annotation.Identifier;

/**
 * Prunes the tool outputs of older turns like {@link ToolOutputPruningStrategy}, but keeps their most valuable details
 * in one message at the start of the view, the ledger, instead of a preview in each stub.
 * <p>
 * An output is cut into small units, and a decision model ranks them: which one gives the most important detail of
 * something the assistant's reply mentions, which the reply leaves out? Each output is ranked once, when it is first
 * pruned. The units of all the outputs then compete for one budget, what {@code tool-output-pruning} spends on the same
 * conversation ({@code preview-chars} times the number of outputs): an output with several valuable details can take
 * the room of outputs that have none. The ledger is rebuilt at each compaction, so a better unit of a newer output can
 * replace an older one.
 * <p>
 * The ledger is a pinned message (see {@link CompactionMessages#pinned(String)}): in a pipeline, the steps that run
 * after this strategy summarize or drop the old turns, and keep the ledger. It takes at most a quarter of the token
 * target, so that it leaves room for the conversation, and it is never what makes a view exceed the context window.
 * <p>
 * An output that cannot be ranked (its turn has no assistant reply, or the decision model fails) keeps a preview in its
 * stub, as {@code tool-output-pruning} does.
 */
@Singleton
@Identifier(Strategies.FACT_LEDGER)
@Experimental("This feature is experimental and the API is subject to change")
public class FactLedgerStrategy implements CompactionStrategy {

    private static final Logger LOG = Logger.getLogger(FactLedgerStrategy.class);

    static final DecisionRanking.Question QUESTION = new DecisionRanking.Question(
            "Which excerpt of the tool output gives the most important detail of something the assistant's reply"
                    + " mentions, which the reply itself leaves out?",
            "None of them: the excerpts are about things the assistant's reply does not mention, are formatting or"
                    + " boilerplate, or only repeat what the reply states");

    /** The most characters of a unit. */
    static final int UNIT_CHARS = 80;

    /** The share of the token target the ledger can take. */
    static final double MAX_TARGET_SHARE = 0.25;

    static final String LEDGER_HEADER = "Details kept verbatim from the tool outputs pruned from this conversation:";

    /** Put between two units of a tool call that do not follow each other in its output. */
    static final String SEPARATOR = " … ";

    // What the decision model is told about a turn is cut part by part, to leave room for the units in a request
    private static final int MAX_GOAL_CHARS = 500;
    private static final int MAX_REQUEST_CHARS = 500;
    private static final int MAX_ARGUMENTS_CHARS = 200;
    private static final int MAX_REPLY_CHARS = 800;

    /**
     * @param previewChars the average number of characters of an output kept in the ledger: its budget is this number
     *        times the number of ranked outputs
     * @param retrievalTool whether stubs tell the model how to read the output again
     */
    public record Options(int keepLastTurns, int minChars, int previewChars, boolean retrievalTool) {
    }

    /**
     * A tool output that is pruned.
     *
     * @param turn the turn of the output
     * @param exchange the segment holding the tool call and the output
     */
    private record Candidate(Conversation.Turn turn, Conversation.Segment exchange, ToolExecutionResultMessage output) {

        /**
         * @return the arguments of the tool call that produced the output, empty if unknown
         */
        String arguments() {
            if (exchange.first() instanceof AiMessage ai && ai.hasToolExecutionRequests()) {
                for (ToolExecutionRequest request : ai.toolExecutionRequests()) {
                    if (Objects.equals(request.id(), output.id()) && Objects.equals(request.name(), output.toolName())
                            && request.arguments() != null) {
                        return request.arguments();
                    }
                }
            }
            return "";
        }
    }

    /**
     * A unit of a ranked output.
     */
    private record Unit(int output, int index, String text, double score) {
    }

    private final Options options;
    private final ToolOutputArchive archive;
    private final DecisionModel decisionModel;

    @Inject
    public FactLedgerStrategy(CompactionConfig config, CompactionModelsConfig models, ToolOutputArchive archive,
            @Any Instance<DecisionModel> decisionModels) {
        this(config.defaultProfile(), archive, DecisionRanking.model(models, decisionModels));
    }

    public FactLedgerStrategy(CompactionConfig.Profile profile, ToolOutputArchive archive, DecisionModel decisionModel) {
        this(new Options(profile.toolOutputPruning().keepLastTurns(), profile.toolOutputPruning().minChars(),
                profile.toolOutputPruning().previewChars(),
                profile.toolOutputPruning().retrieval() == CompactionConfig.Profile.ToolOutputPruning.Retrieval.TOOL),
                archive, decisionModel);
    }

    public FactLedgerStrategy(Options options, ToolOutputArchive archive, DecisionModel decisionModel) {
        this.options = options;
        this.archive = archive;
        this.decisionModel = decisionModel;
    }

    @Override
    public List<ChatMessage> compact(Conversation conversation, CompactionContext context) {
        DecisionRanking.ensureModel(Strategies.FACT_LEDGER, decisionModel);
        List<Candidate> candidates = candidates(conversation.turns());
        if (candidates.isEmpty()) {
            return conversation.toMessages();
        }
        List<List<String>> units = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        for (Candidate candidate : candidates) {
            units.add(chunk(candidate.output().text(), UNIT_CHARS));
            keys.add(candidate.output().id() + "#" + candidate.output().text().hashCode());
        }
        Map<String, Object> cache = context.state(Strategies.FACT_LEDGER);
        rank(conversation, candidates, units, keys, cache, context);
        if (!hasDerivedToolResult(conversation)) {
            // the conversation is the original history: forget the outputs that left it, so the cache does not outgrow it
            cache.keySet().retainAll(new HashSet<>(keys));
        }

        // the units of the ranked outputs compete for one budget
        List<Unit> ranked = new ArrayList<>();
        int rankedOutputs = 0;
        for (int i = 0; i < candidates.size(); i++) {
            double[] scores = (double[]) cache.get(keys.get(i));
            if (scores == null) {
                continue;
            }
            rankedOutputs++;
            for (int j = 0; j < units.get(i).size(); j++) {
                if (scores[j] > 0) {
                    ranked.add(new Unit(i, j, units.get(i).get(j), scores[j]));
                }
            }
        }
        ranked.sort(new Comparator<Unit>() {
            @Override
            public int compare(Unit a, Unit b) {
                int byScore = Double.compare(b.score(), a.score());
                if (byScore != 0) {
                    return byScore;
                }
                return a.output() != b.output() ? Integer.compare(a.output(), b.output())
                        : Integer.compare(a.index(), b.index());
            }
        });
        int remaining = options.previewChars() * rankedOutputs;
        // by decreasing score
        List<Unit> kept = new ArrayList<>();
        Set<String> texts = new HashSet<>();
        for (Unit unit : ranked) {
            // a unit already in the ledger is not listed twice: the same tool call may have been made again
            if (unit.text().length() <= remaining && texts.add(unit.text())) {
                kept.add(unit);
                remaining -= unit.text().length();
            }
        }

        Map<ChatMessage, ChatMessage> stubs = new IdentityHashMap<>();
        long savedChars = 0;
        for (int i = 0; i < candidates.size(); i++) {
            ToolExecutionResultMessage output = candidates.get(i).output();
            int preview = cache.containsKey(keys.get(i)) ? 0 : options.previewChars();
            if (preview < output.text().length()) {
                stubs.put(output, stub(output, preview, context));
                savedChars += output.text().length();
            }
        }
        List<Conversation.Segment> segments = new ArrayList<>(replace(conversation, stubs));

        // the units with the lowest scores leave the ledger until it fits the tokens it can take
        int maxTokens = maxTokens(conversation.assemble(segments), context);
        ChatMessage ledger = null;
        while (!kept.isEmpty()) {
            ledger = CompactionMessages.pinned(ledger(candidates, kept));
            if (context.tokens(List.of(ledger)) <= maxTokens) {
                break;
            }
            kept.remove(kept.size() - 1);
            ledger = null;
        }
        if (ledger != null) {
            segments.add(0, new Conversation.Segment(Conversation.Kind.SUMMARY, List.of(ledger)));
        }
        List<ChatMessage> view = conversation.assemble(segments);
        if (context.tokens(view) >= context.tokens(conversation.toMessages())) {
            // a few short outputs: the ledger and the stubs would take more room than the outputs
            context.note(Strategies.FACT_LEDGER, "kept the tool outputs: their ledger would not be shorter");
            return conversation.toMessages();
        }
        context.note(Strategies.FACT_LEDGER, "pruned " + stubs.size() + " tool outputs (" + savedChars
                + " chars archived), kept " + kept.size() + " of their details in the ledger");
        return view;
    }

    /**
     * @param withoutLedger the view without the ledger
     * @return the most tokens the ledger can take: a share of the token target, and no more than what is left of the
     *         context window. A view that exceeds the window without the ledger is left to the next steps of a pipeline.
     */
    private static int maxTokens(List<ChatMessage> withoutLedger, CompactionContext context) {
        int maxTokens = (int) (context.budget().target() * MAX_TARGET_SHARE);
        int room = context.budget().usable() - context.tokens(withoutLedger);
        return room < 0 ? maxTokens : Math.min(maxTokens, room);
    }

    /**
     * @return the original tool outputs of at least {@code min-chars} characters, in the turns older than the last
     *         {@code keep-last-turns} ones: the rule of {@link ToolOutputPruningStrategy}
     */
    private List<Candidate> candidates(List<Conversation.Turn> turns) {
        int protectedFrom = Math.max(0, turns.size() - options.keepLastTurns());
        List<Candidate> candidates = new ArrayList<>();
        for (Conversation.Turn turn : turns) {
            if (turn.index() >= protectedFrom) {
                break;
            }
            for (Conversation.Segment segment : turn.segments()) {
                if (segment.kind() != Conversation.Kind.TOOL_EXCHANGE) {
                    continue;
                }
                for (ChatMessage message : segment.messages()) {
                    if (message instanceof ToolExecutionResultMessage output && !CompactionMessages.isDerived(output)
                            && output.text() != null && output.text().length() >= options.minChars()) {
                        candidates.add(new Candidate(turn, segment, output));
                    }
                }
            }
        }
        return candidates;
    }

    /**
     * Archives the output and creates the stub that replaces it, in the format of {@link ToolOutputPruningStrategy}.
     *
     * @param previewChars the number of first characters of the output shown in the stub, 0 for none
     */
    private ToolExecutionResultMessage stub(ToolExecutionResultMessage output, int previewChars,
            CompactionContext context) {
        String text = output.text();
        String reference = archive == null ? null : archive.put(context.memoryId(), output.id(), text);
        StringBuilder stub = new StringBuilder("[Output of ").append(output.toolName()).append(" pruned (")
                .append(text.length()).append(" chars).");
        if (previewChars > 0) {
            stub.append(" Preview: ").append(text.substring(0, Math.min(previewChars, text.length())).replace('\n', ' '))
                    .append("...");
        }
        if (options.retrievalTool() && reference != null) {
            stub.append(" Read it with ").append(ArchivedToolOutputs.TOOL_NAME).append(" reference=\"")
                    .append(reference).append('"');
        }
        stub.append(']');
        return CompactionMessages.replaceToolResult(output, stub.toString(), CompactionMessages.KIND_PRUNED);
    }

    /**
     * @param replacements the message replacing each replaced message, by identity
     * @return the segments of the conversation, with the replaced messages
     */
    private static List<Conversation.Segment> replace(Conversation conversation,
            Map<ChatMessage, ChatMessage> replacements) {
        List<Conversation.Segment> result = new ArrayList<>();
        for (Conversation.Segment segment : conversation.segments()) {
            List<ChatMessage> rewritten = null;
            for (int i = 0; i < segment.messages().size(); i++) {
                ChatMessage replacement = replacements.get(segment.messages().get(i));
                if (replacement != null) {
                    if (rewritten == null) {
                        rewritten = new ArrayList<>(segment.messages());
                    }
                    rewritten.set(i, replacement);
                }
            }
            result.add(rewritten == null ? segment : new Conversation.Segment(segment.kind(), rewritten));
        }
        return result;
    }

    /**
     * Ranks the units of the outputs that are not ranked yet, and caches their scores. A failed ranking is not cached:
     * the output keeps a preview this time, and is ranked again by the next compaction.
     */
    private void rank(Conversation conversation, List<Candidate> candidates, List<List<String>> units,
            List<String> keys, Map<String, Object> cache, CompactionContext context) {
        String goal = goal(conversation);
        // identical outputs of the same tool call are ranked once
        Map<String, DecisionRanking.Pending> pending = new LinkedHashMap<>();
        for (int i = 0; i < candidates.size(); i++) {
            String key = keys.get(i);
            if (cache.containsKey(key) || pending.containsKey(key)) {
                continue;
            }
            String description = describe(goal, candidates.get(i));
            if (description != null) {
                pending.put(key, DecisionRanking.rank(decisionModel, description, QUESTION, units.get(i)));
            }
        }
        int ranked = 0;
        int requests = 0;
        int failed = 0;
        Throwable failure = null;
        for (Map.Entry<String, DecisionRanking.Pending> entry : pending.entrySet()) {
            DecisionRanking.Scores scores = entry.getValue().await();
            requests += scores.requests();
            if (scores.failed()) {
                failed++;
                failure = failure == null ? scores.failure() : failure;
            } else {
                cache.put(entry.getKey(), scores.values());
                ranked++;
            }
        }
        if (ranked > 0) {
            context.note(Strategies.FACT_LEDGER, "ranked the details of " + ranked + " tool outputs (" + requests
                    + " decision requests)");
        }
        if (failed > 0) {
            LOG.warnf(failure, "Ranking the details of %d tool outputs of conversation %s failed, using a preview", failed,
                    context.memoryId());
            context.note(Strategies.FACT_LEDGER, "ranking failed for " + failed + " tool outputs ("
                    + failure.getMessage() + "), used a preview");
        }
    }

    private static boolean hasDerivedToolResult(Conversation conversation) {
        for (Conversation.Segment segment : conversation.segments()) {
            for (ChatMessage message : segment.messages()) {
                if (message instanceof ToolExecutionResultMessage && CompactionMessages.isDerived(message)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * @return the ledger: one line per tool call, in the order of the conversation, with its kept units in the order of
     *         the output
     */
    private static String ledger(List<Candidate> candidates, List<Unit> units) {
        List<Unit> kept = new ArrayList<>(units);
        kept.sort(new Comparator<Unit>() {
            @Override
            public int compare(Unit a, Unit b) {
                return a.output() != b.output() ? Integer.compare(a.output(), b.output())
                        : Integer.compare(a.index(), b.index());
            }
        });
        // the units of each tool call; a call made twice has one line
        Map<String, StringBuilder> lines = new LinkedHashMap<>();
        Unit previous = null;
        for (Unit unit : kept) {
            Candidate candidate = candidates.get(unit.output());
            String call = candidate.output().toolName() + " "
                    + cap(candidate.arguments(), MAX_ARGUMENTS_CHARS).replace('\n', ' ');
            StringBuilder line = lines.get(call);
            if (line == null) {
                line = new StringBuilder();
                lines.put(call, line);
            } else {
                boolean follows = previous != null && previous.output() == unit.output()
                        && previous.index() + 1 == unit.index();
                line.append(follows ? " " : SEPARATOR);
            }
            line.append(unit.text());
            previous = unit;
        }
        StringBuilder ledger = new StringBuilder(LEDGER_HEADER);
        for (Map.Entry<String, StringBuilder> line : lines.entrySet()) {
            ledger.append("\n- ").append(line.getKey().strip()).append(": ").append(line.getValue());
        }
        return ledger.toString();
    }

    /**
     * @return the first user message of the conversation, which usually states its goal, or {@code null}
     */
    private static String goal(Conversation conversation) {
        for (Conversation.Segment segment : conversation.segments()) {
            if (segment.kind() == Conversation.Kind.USER) {
                return CompactionMessages.text(segment.first());
            }
        }
        return null;
    }

    /**
     * What the decision model is told about an output: the goal of the conversation, and the request, the tool call
     * and the assistant's reply of the turn that produced it.
     *
     * @return {@code null} when the turn has no assistant reply
     */
    private static String describe(String goal, Candidate candidate) {
        Conversation.Turn turn = candidate.turn();
        String request = turn.first() instanceof UserMessage && !CompactionMessages.isDerived(turn.first())
                ? CompactionMessages.text(turn.first())
                : null;
        StringBuilder reply = new StringBuilder();
        for (ChatMessage message : turn.messages()) {
            if (message instanceof AiMessage ai && ai.text() != null && !ai.text().isBlank()) {
                reply.append(reply.isEmpty() ? "" : " ").append(ai.text());
            }
        }
        if (reply.isEmpty()) {
            return null;
        }
        StringBuilder description = new StringBuilder();
        if (goal != null && !goal.equals(request)) {
            description.append("Goal of the conversation: ").append(cap(goal, MAX_GOAL_CHARS)).append('\n');
        }
        if (request != null) {
            description.append("User request: ").append(cap(request, MAX_REQUEST_CHARS)).append('\n');
        }
        description.append("Tool call: ").append(candidate.output().toolName()).append(' ')
                .append(cap(candidate.arguments(), MAX_ARGUMENTS_CHARS)).append('\n');
        description.append("Assistant reply: ").append(cap(reply.toString(), MAX_REPLY_CHARS));
        return description.toString();
    }

    private static String cap(String text, int maxChars) {
        return text.length() <= maxChars ? text : text.substring(0, maxChars);
    }

    /**
     * Cuts a text into units of at most {@code maxChars} characters, whatever its format: lines are packed together up
     * to the limit, and a longer line is cut after its last comma, semicolon or space within the limit. Lines are joined
     * with a space, so a unit has no line break.
     */
    static List<String> chunk(String text, int maxChars) {
        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String line : text.split("\n")) {
            String rest = line.strip();
            while (!rest.isEmpty()) {
                String piece = rest;
                if (rest.length() > maxChars) {
                    int cut = cut(rest, maxChars);
                    piece = rest.substring(0, cut).strip();
                    rest = rest.substring(cut).strip();
                } else {
                    rest = "";
                }
                if (!current.isEmpty() && current.length() + 1 + piece.length() > maxChars) {
                    chunks.add(current.toString());
                    current.setLength(0);
                }
                if (!current.isEmpty()) {
                    current.append(' ');
                }
                current.append(piece);
            }
        }
        if (!current.isEmpty()) {
            chunks.add(current.toString());
        }
        return chunks;
    }

    /**
     * @return where to cut a line longer than {@code maxChars}: after its last comma, semicolon or space within the
     *         limit, or at the limit when it has none
     */
    private static int cut(String line, int maxChars) {
        for (int i = maxChars - 1; i > 0; i--) {
            char c = line.charAt(i);
            if (c == ',' || c == ';' || c == ' ') {
                return i + 1;
            }
        }
        return maxChars;
    }

    @Override
    public String description() {
        return "Replaces tool outputs older than " + options.keepLastTurns()
                + " turns with an archived stub, and keeps the details a decision model ranks first in a ledger message";
    }
}
