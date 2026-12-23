package io.quarkiverse.langchain4j.agentic.devmode;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.agent.ErrorContext;
import dev.langchain4j.agentic.agent.ErrorRecoveryResult;
import dev.langchain4j.agentic.declarative.ActivationCondition;
import dev.langchain4j.agentic.declarative.AgenticScopeStoreSupplier;
import dev.langchain4j.agentic.declarative.ChatModelSupplier;
import dev.langchain4j.agentic.declarative.ConditionalAgent;
import dev.langchain4j.agentic.declarative.ErrorHandler;
import dev.langchain4j.agentic.declarative.ExitCondition;
import dev.langchain4j.agentic.declarative.LoopAgent;
import dev.langchain4j.agentic.declarative.ParallelAgent;
import dev.langchain4j.agentic.declarative.SequenceAgent;
import dev.langchain4j.agentic.observability.MonitoredAgent;
import dev.langchain4j.agentic.scope.AgenticScopeStore;
import dev.langchain4j.agentic.scope.InMemoryAgenticScopeStore;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import io.quarkiverse.langchain4j.ToolBox;
import io.quarkus.arc.Unremovable;

/**
 * Agentic systems of the Dev UI test application: a story workflow using every workflow type, a {@link MonitoredAgent}
 * root carrying its own monitor, a {@code @Dependent} root getting a new instance for each request, a root retrying
 * a failed sub-agent and a root whose store keeps checkpoints.
 */
public class AgenticDevUiApp {

    @Singleton
    public static class WordCounter {

        @Tool("Counts the words of a text")
        public int countWords(String text) {
            return text.split("\\s+").length;
        }
    }

    @Path("/monitor")
    public static class MonitorResource {

        @Inject
        StoryWorkflow storyWorkflow;

        @Inject
        MonitoredDesk monitoredDesk;

        @GET
        @Path("/own-monitor-sessions")
        public String ownMonitorSessions() {
            return String.valueOf(monitoredDesk.agentMonitor().allMemoryIds());
        }
    }

    @Path("/scoped")
    public static class ScopedDeskResource {

        @Inject
        Instance<ScopedDesk> scopedDesks;

        @GET
        @Path("/{session}")
        public String greet(@PathParam("session") String session) {
            Instance.Handle<ScopedDesk> handle = scopedDesks.getHandle();
            try {
                return handle.get().greet(session, "hello");
            } finally {
                handle.destroy();
            }
        }
    }

    public interface StoryWorkflow {

        @SequenceAgent(description = "Writes, reviews and publishes a story", outputKey = "story", subAgents = {
                CreativeWriter.class, StyleReviewLoop.class, ParallelReviews.class, PublishRouter.class })
        String write(@MemoryId String session, @V("topic") String topic, @V("style") String style,
                @V("audience") String audience);
    }

    public interface MonitoredDesk extends MonitoredAgent {

        @SequenceAgent(description = "Answers with its own AgentMonitor", outputKey = "greeting", subAgents = Greeter.class)
        String greet(@MemoryId String session, @V("topic") String topic);
    }

    @Dependent
    public interface ScopedDesk {

        @SequenceAgent(description = "Answers with a new instance for each request", outputKey = "greeting", subAgents = Greeter.class)
        String greet(@MemoryId String session, @V("topic") String topic);
    }

    public interface RetryingDesk {

        @SequenceAgent(description = "Retries a step failing once", outputKey = "draft", subAgents = FlakyStep.class)
        String retry(@MemoryId String session, @V("topic") String topic);

        @ErrorHandler
        static ErrorRecoveryResult onError(ErrorContext context) {
            return ErrorRecoveryResult.retry();
        }
    }

    public interface CheckpointedDesk {

        @SequenceAgent(description = "Keeps a checkpoint of each step", outputKey = "wordCount", subAgents = {
                Drafter.class, LengthChecker.class })
        int count(@MemoryId String session, @V("topic") String topic);

        @AgenticScopeStoreSupplier
        static AgenticScopeStore store() {
            return new InMemoryAgenticScopeStore();
        }
    }

    @ApplicationScoped
    @Unremovable
    public static class Drafter {

        @Agent(description = "Drafts a story", outputKey = "story")
        public String draft(@V("topic") String topic) {
            return "A story about " + topic;
        }
    }

    @ApplicationScoped
    @Unremovable
    public static class FlakyStep {

        private final Set<String> failedTopics = ConcurrentHashMap.newKeySet();

        @Agent(description = "Fails the first time it sees a topic", outputKey = "draft")
        public String flaky(@V("topic") String topic) {
            if (failedTopics.add(topic)) {
                throw new IllegalStateException("Transient failure for " + topic);
            }
            return "draft of " + topic;
        }
    }

    public interface Greeter {

        @UserMessage("{{topic}}")
        @Agent(description = "Greets", outputKey = "greeting")
        String sayHello(@V("topic") String topic);

        @ChatModelSupplier
        static ChatModel chatModel() {
            return new ScriptedChatModel("greeter");
        }
    }

    public interface CreativeWriter {

        @UserMessage("{{topic}}")
        @Agent(description = "Generate a story based on the given topic", outputKey = "story")
        @ToolBox(WordCounter.class)
        String generateStory(@V("topic") String topic);

        @ChatModelSupplier
        static ChatModel chatModel() {
            return new ScriptedChatModel("writer");
        }
    }

    public interface StyleReviewLoop {

        @LoopAgent(description = "Review the story until it matches the style", outputKey = "story", maxIterations = 3, subAgents = {
                StyleScorer.class, StyleEditor.class })
        String review(@V("story") String story);

        @ExitCondition(description = "score >= 0.8", testExitAtLoopEnd = true)
        static boolean exit(@V("score") double score) {
            return score >= 0.8;
        }
    }

    public interface StyleScorer {

        @UserMessage("Score {{story}} for {{style}}")
        @Agent(description = "Score a story against a style", outputKey = "score")
        double scoreStyle(@V("story") String story, @V("style") String style);

        @ChatModelSupplier
        static ChatModel chatModel() {
            return new ScriptedChatModel("scorer");
        }
    }

    public interface StyleEditor {

        @UserMessage("{{story}}")
        @Agent(description = "Edit a story to better fit a given style", outputKey = "story")
        String editStory(@V("story") String story, @V("style") String style);

        @ChatModelSupplier
        static ChatModel chatModel() {
            return new ScriptedChatModel("editor");
        }
    }

    public interface ParallelReviews {

        @ParallelAgent(description = "Review the story from several angles", outputKey = "reviews", subAgents = {
                AudienceReviewer.class, LengthChecker.class })
        String reviewAll(@V("story") String story);
    }

    public interface AudienceReviewer {

        @UserMessage("Review {{story}} for {{audience}}")
        @Agent(description = "Check the story fits the audience", outputKey = "audienceReview", async = true)
        String reviewAudience(@V("story") String story, @V("audience") String audience);

        @ChatModelSupplier
        static ChatModel chatModel() {
            return new ScriptedChatModel("audience");
        }
    }

    @ApplicationScoped
    @Unremovable
    public static class LengthChecker {

        @Agent(description = "Count the words of the story", outputKey = "wordCount")
        public int checkLength(@V("story") String story) {
            return story.split("\\s+").length;
        }
    }

    public interface PublishRouter {

        @ConditionalAgent(description = "Publish on the right channel", outputKey = "published", subAgents = {
                BlogPublisher.class, NewsletterPublisher.class })
        String publish(@V("story") String story);

        @ActivationCondition(value = BlogPublisher.class, description = "wordCount > 10")
        static boolean blog(@V("wordCount") int wordCount) {
            return wordCount > 10;
        }

        @ActivationCondition(value = NewsletterPublisher.class, description = "wordCount <= 10")
        static boolean newsletter(@V("wordCount") int wordCount) {
            return wordCount <= 10;
        }
    }

    public interface BlogPublisher {

        @UserMessage("Publish {{story}}")
        @Agent(description = "Publish the story on the blog", outputKey = "published")
        String publishBlog(@V("story") String story);

        @ChatModelSupplier
        static ChatModel chatModel() {
            return new ScriptedChatModel("blog");
        }
    }

    public interface NewsletterPublisher {

        @UserMessage("Send {{story}}")
        @Agent(description = "Send the story in the newsletter", outputKey = "published")
        String publishNewsletter(@V("story") String story);

        @ChatModelSupplier
        static ChatModel chatModel() {
            return new ScriptedChatModel("newsletter");
        }
    }
}
