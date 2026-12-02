package io.quarkiverse.langchain4j.agentic.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.ActivationCondition;
import dev.langchain4j.agentic.declarative.ChatModelSupplier;
import dev.langchain4j.agentic.declarative.DecisionModelSupplier;
import dev.langchain4j.agentic.declarative.HumanInTheLoop;
import dev.langchain4j.agentic.declarative.LoopAgent;
import dev.langchain4j.agentic.declarative.ParallelAgent;
import dev.langchain4j.agentic.declarative.PlannerAgent;
import dev.langchain4j.agentic.declarative.PlannerSupplier;
import dev.langchain4j.agentic.declarative.SequenceAgent;
import dev.langchain4j.agentic.observability.AgentListener;
import dev.langchain4j.agentic.observability.AgentSkipped;
import dev.langchain4j.agentic.planner.AgentCondition;
import dev.langchain4j.agentic.planner.AgentInstance;
import dev.langchain4j.agentic.planner.Planner;
import dev.langchain4j.agentic.workflow.impl.SequentialPlanner;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.decision.DecisionModel;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import dev.langchain4j.service.decision.Decide;
import io.quarkiverse.langchain4j.agentic.deployment.decision.FixedDecisionModel;
import io.quarkiverse.langchain4j.agentic.runtime.CdiBean;
import io.quarkus.arc.ClientProxy;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Verifies the activation condition that an agent declares for itself, an {@code @ActivationCondition} method without
 * a value, on every kind of agent: invoked as a sub-agent with a false condition the agent is skipped, so it writes
 * nothing to the {@code AgenticScope} and its parent returns {@code null}.
 */
public class AgentActivationConditionTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Agents.FixedResponseChatModel.class, FixedDecisionModel.class))
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.api-key", "whatever")
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true");

    /** The topic for which every condition of this test is false. */
    static final String FORBIDDEN_TOPIC = "war";

    @ApplicationScoped
    public static class Policy {
        public boolean allows(String topic) {
            return !FORBIDDEN_TOPIC.equals(topic);
        }
    }

    @ApplicationScoped
    public static class SkipListener implements AgentListener {

        private final List<String> skips = new CopyOnWriteArrayList<>();

        List<String> skips() {
            return skips;
        }

        @Override
        public void onAgentSkipped(AgentSkipped agentSkipped) {
            skips.add(agentSkipped.agentName() + ": " + agentSkipped.reason());
        }
    }

    // ── An AI agent interface ──

    public interface Writer {
        @UserMessage("Write a story about {{topic}}")
        @Agent(name = "writer", description = "Writes a story", outputKey = "story")
        String write(@V("topic") String topic);

        @ChatModelSupplier
        static ChatModel model() {
            return new Agents.FixedResponseChatModel("a story");
        }

        @ActivationCondition(description = "the topic is allowed")
        static boolean allowed(@V("topic") String topic) {
            return !FORBIDDEN_TOPIC.equals(topic);
        }
    }

    public interface Story {
        @SequenceAgent(outputKey = "story", subAgents = Writer.class)
        String write(@V("topic") String topic);
    }

    @Inject
    Story story;

    @Inject
    Writer writer;

    @Inject
    SkipListener skipListener;

    @Test
    void aiAgent() {
        assertThat(story.write(FORBIDDEN_TOPIC)).isNull();
        assertThat(story.write("dragons")).isEqualTo("a story");
    }

    @Test
    void conditionIsIgnoredWhenTheAgentIsTheRoot() {
        assertThat(writer.write(FORBIDDEN_TOPIC)).isEqualTo("a story");
    }

    @Test
    void listenerBeanIsNotifiedOfTheSkip() {
        skipListener.skips().clear();
        story.write("dragons");
        assertThat(skipListener.skips()).isEmpty();
        story.write(FORBIDDEN_TOPIC);
        assertThat(skipListener.skips()).containsExactly("writer: activation condition is false: the topic is allowed");
    }

    @Test
    void conditionIsExposedByTheSubAgentOfTheRoot() {
        // what the topology report of langchain4j-agentic reads
        AgentInstance subAgent = ((AgentInstance) ClientProxy.unwrap(story)).subagents().get(0);
        AgentCondition condition = subAgent.activationCondition();
        assertThat(condition).isNotNull();
        assertThat(condition.description()).isEqualTo("the topic is allowed");
    }

    // ── An AI agent interface, with a CDI bean among the parameters of its condition ──

    public interface Editor {
        @UserMessage("Edit a story about {{topic}}")
        @Agent(description = "Edits a story", outputKey = "edited")
        String edit(@V("topic") String topic);

        @ChatModelSupplier
        static ChatModel model() {
            return new Agents.FixedResponseChatModel("an edited story");
        }

        @ActivationCondition
        static boolean allowed(@V("topic") String topic, @CdiBean Policy policy) {
            return policy.allows(topic);
        }
    }

    public interface EditedStory {
        @SequenceAgent(outputKey = "edited", subAgents = Editor.class)
        String write(@V("topic") String topic);
    }

    @Inject
    EditedStory editedStory;

    @Test
    void aiAgentWithACdiBeanParameter() {
        assertThat(editedStory.write(FORBIDDEN_TOPIC)).isNull();
        assertThat(editedStory.write("dragons")).isEqualTo("an edited story");
    }

    // ── Workflow and planner interfaces: when they are skipped, their sub-agent does not run ──

    public static class Tagger {
        @Agent(description = "Tags a topic", outputKey = "tag")
        public static String tag(@V("topic") String topic) {
            return "#" + topic;
        }
    }

    public interface TaggingSequence {
        @SequenceAgent(outputKey = "tag", subAgents = Tagger.class)
        String tag(@V("topic") String topic);

        @ActivationCondition
        static boolean allowed(@V("topic") String topic) {
            return !FORBIDDEN_TOPIC.equals(topic);
        }
    }

    public interface SequenceRoot {
        @SequenceAgent(outputKey = "tag", subAgents = TaggingSequence.class)
        String run(@V("topic") String topic);
    }

    public interface TaggingLoop {
        @LoopAgent(outputKey = "tag", maxIterations = 1, subAgents = Tagger.class)
        String tag(@V("topic") String topic);

        @ActivationCondition
        static boolean allowed(@V("topic") String topic) {
            return !FORBIDDEN_TOPIC.equals(topic);
        }
    }

    public interface LoopRoot {
        @SequenceAgent(outputKey = "tag", subAgents = TaggingLoop.class)
        String run(@V("topic") String topic);
    }

    public interface TaggingParallel {
        @ParallelAgent(outputKey = "tag", subAgents = Tagger.class)
        String tag(@V("topic") String topic);

        @ActivationCondition
        static boolean allowed(@V("topic") String topic) {
            return !FORBIDDEN_TOPIC.equals(topic);
        }
    }

    public interface ParallelRoot {
        @SequenceAgent(outputKey = "tag", subAgents = TaggingParallel.class)
        String run(@V("topic") String topic);
    }

    public interface TaggingPlanner {
        @PlannerAgent(outputKey = "tag", subAgents = Tagger.class)
        String tag(@V("topic") String topic);

        @PlannerSupplier
        static Planner planner() {
            return new SequentialPlanner();
        }

        @ActivationCondition
        static boolean allowed(@V("topic") String topic) {
            return !FORBIDDEN_TOPIC.equals(topic);
        }
    }

    public interface PlannerRoot {
        @SequenceAgent(outputKey = "tag", subAgents = TaggingPlanner.class)
        String run(@V("topic") String topic);
    }

    @Inject
    SequenceRoot sequenceRoot;

    @Inject
    LoopRoot loopRoot;

    @Inject
    ParallelRoot parallelRoot;

    @Inject
    PlannerRoot plannerRoot;

    @Test
    void sequenceAgent() {
        assertThat(sequenceRoot.run(FORBIDDEN_TOPIC)).isNull();
        assertThat(sequenceRoot.run("dragons")).isEqualTo("#dragons");
    }

    @Test
    void loopAgent() {
        assertThat(loopRoot.run(FORBIDDEN_TOPIC)).isNull();
        assertThat(loopRoot.run("dragons")).isEqualTo("#dragons");
    }

    @Test
    void parallelAgent() {
        assertThat(parallelRoot.run(FORBIDDEN_TOPIC)).isNull();
        assertThat(parallelRoot.run("dragons")).isEqualTo("#dragons");
    }

    @Test
    void plannerAgent() {
        assertThat(plannerRoot.run(FORBIDDEN_TOPIC)).isNull();
        assertThat(plannerRoot.run("dragons")).isEqualTo("#dragons");
    }

    // ── A decision agent ──

    public enum Audience {
        KIDS,
        ADULTS
    }

    public interface AudiencePicker {
        @Decide("Who is this topic for?")
        @Agent(description = "Picks the audience of a topic", outputKey = "audience")
        Audience pick(@V("topic") String topic);

        @DecisionModelSupplier
        static DecisionModel model() {
            return new FixedDecisionModel("fixed").choice("pick", "KIDS", Map.of("KIDS", 0.8, "ADULTS", 0.2));
        }

        @ActivationCondition
        static boolean allowed(@V("topic") String topic) {
            return !FORBIDDEN_TOPIC.equals(topic);
        }
    }

    public interface TopicAudience {
        @SequenceAgent(outputKey = "audience", subAgents = AudiencePicker.class)
        Audience of(@V("topic") String topic);
    }

    @Inject
    TopicAudience topicAudience;

    @Test
    void decisionAgent() {
        assertThat(topicAudience.of(FORBIDDEN_TOPIC)).isNull();
        assertThat(topicAudience.of("dragons")).isEqualTo(Audience.KIDS);
    }

    // ── Class-based agents ──

    @ApplicationScoped
    public static class Reviewer {

        @Inject
        Policy policy;

        @UserMessage("Review a story about {{topic}}")
        @Agent(description = "Reviews a story", outputKey = "review")
        public native String review(@V("topic") String topic);

        @ChatModelSupplier
        ChatModel model() {
            return new Agents.FixedResponseChatModel("a review");
        }

        @ActivationCondition
        boolean allowed(@V("topic") String topic) {
            return policy.allows(topic);
        }
    }

    public interface ReviewedStory {
        @SequenceAgent(outputKey = "review", subAgents = Reviewer.class)
        String write(@V("topic") String topic);
    }

    @ApplicationScoped
    public static class Summarizer {

        @UserMessage("Summarize a story about {{topic}}")
        @Agent(description = "Summarizes a story", outputKey = "summary")
        public native String summarize(@V("topic") String topic);

        @ChatModelSupplier
        ChatModel model() {
            return new Agents.FixedResponseChatModel("a summary");
        }

        @ActivationCondition
        public static boolean allowed(@V("topic") String topic) {
            return !FORBIDDEN_TOPIC.equals(topic);
        }
    }

    public interface SummarizedStory {
        @SequenceAgent(outputKey = "summary", subAgents = Summarizer.class)
        String write(@V("topic") String topic);
    }

    @Inject
    ReviewedStory reviewedStory;

    @Inject
    SummarizedStory summarizedStory;

    @Test
    void classBasedAgentWithAnInstanceConditionUsingAnInjectedBean() {
        assertThat(reviewedStory.write(FORBIDDEN_TOPIC)).isNull();
        assertThat(reviewedStory.write("dragons")).isEqualTo("a review");
    }

    @Test
    void classBasedAgentWithAStaticCondition() {
        assertThat(summarizedStory.write(FORBIDDEN_TOPIC)).isNull();
        assertThat(summarizedStory.write("dragons")).isEqualTo("a summary");
    }

    // ── The agents that langchain4j-agentic builds by itself: non-AI and human-in-the-loop ──

    public static class Greeter {
        @Agent(description = "Greets a topic", outputKey = "greeting")
        public static String greet(@V("topic") String topic) {
            return "Hello " + topic;
        }

        @ActivationCondition
        public static boolean allowed(@V("topic") String topic) {
            return !FORBIDDEN_TOPIC.equals(topic);
        }
    }

    public interface Greeting {
        @SequenceAgent(outputKey = "greeting", subAgents = Greeter.class)
        String of(@V("topic") String topic);
    }

    public static class Announcer {

        @ActivationCondition
        boolean allowed(@V("topic") String topic) {
            return true;
        }
    }

    /**
     * No scope annotation: an application scoped bean. Its condition overrides the one of its superclass, so the agent
     * still has a single condition.
     */
    public static class Shouter extends Announcer {

        @Inject
        Policy policy;

        @Agent(description = "Shouts a topic", outputKey = "shout")
        public String shout(@V("topic") String topic) {
            return topic.toUpperCase() + "!";
        }

        @Override
        @ActivationCondition
        boolean allowed(@V("topic") String topic) {
            return policy.allows(topic);
        }
    }

    public interface Shout {
        @SequenceAgent(outputKey = "shout", subAgents = Shouter.class)
        String of(@V("topic") String topic);
    }

    public interface Approver {
        @HumanInTheLoop(description = "Asks to approve a topic", outputKey = "approval")
        static String approve(@V("topic") String topic) {
            return topic + " approved";
        }

        @ActivationCondition
        static boolean allowed(@V("topic") String topic) {
            return !FORBIDDEN_TOPIC.equals(topic);
        }
    }

    public interface Approval {
        @SequenceAgent(outputKey = "approval", subAgents = Approver.class)
        String of(@V("topic") String topic);
    }

    @Inject
    Greeting greeting;

    @Inject
    Shout shout;

    @Inject
    Approval approval;

    @Test
    void staticNonAiAgent() {
        assertThat(greeting.of(FORBIDDEN_TOPIC)).isNull();
        assertThat(greeting.of("dragons")).isEqualTo("Hello dragons");
    }

    @Test
    void nonAiAgentBean() {
        assertThat(shout.of(FORBIDDEN_TOPIC)).isNull();
        assertThat(shout.of("dragons")).isEqualTo("DRAGONS!");
    }

    @Test
    void humanInTheLoop() {
        assertThat(approval.of(FORBIDDEN_TOPIC)).isNull();
        assertThat(approval.of("dragons")).isEqualTo("dragons approved");
    }
}
