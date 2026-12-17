package io.quarkiverse.langchain4j.agentic.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.function.Consumer;

import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.ChatModelSupplier;
import dev.langchain4j.agentic.declarative.SequenceAgent;
import dev.langchain4j.agentic.observability.MonitoredAgent;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import io.quarkus.arc.Arc;
import io.quarkus.test.QuarkusExtensionTest;

public class SharedSubAgentMonitorTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .withApplicationRoot(new Consumer<JavaArchive>() {
                @Override
                public void accept(JavaArchive jar) {
                    jar.addClasses(Agents.EchoResponseChatModel.class, AgentInterceptorTest.Logged.class,
                            AgentInterceptorTest.LoggingInterceptor.class);
                }
            })
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.api-key", "unused")
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true");

    public interface Mailbox extends MonitoredAgent {
        @SequenceAgent(outputKey = "result", subAgents = Extraction.class)
        String process(@V("text") String text);
    }

    public interface Extraction {
        @SequenceAgent(outputKey = "result", subAgents = { Summary.class, Editor.class })
        String extract(@V("text") String text);
    }

    public interface Summary {
        @AgentInterceptorTest.Logged
        @UserMessage("{{text}}")
        @Agent(outputKey = "summary")
        String summarize(@V("text") String text);

        @ChatModelSupplier
        static ChatModel model() {
            return new Agents.EchoResponseChatModel();
        }
    }

    public static class Editor {
        @UserMessage("{{summary}}")
        @Agent(outputKey = "result")
        public native String edit(@V("summary") String summary);

        @ChatModelSupplier
        ChatModel model() {
            return new Agents.EchoResponseChatModel();
        }
    }

    @RequestScoped
    public interface RequestSummary {
        @UserMessage("{{text}}")
        @Agent(outputKey = "summary")
        String summarize(@V("text") String text);

        @ChatModelSupplier
        static ChatModel model() {
            return new Agents.EchoResponseChatModel();
        }
    }

    @RequestScoped
    public interface RequestWorkflow extends MonitoredAgent {
        @SequenceAgent(outputKey = "summary", subAgents = RequestSummary.class)
        String process(@V("text") String text);
    }

    @Inject
    RequestWorkflow requestWorkflow;

    @Inject
    RequestSummary requestSummary;

    @Inject
    @Any
    Instance<Summary> summaries;

    @Inject
    Mailbox mailbox;

    @Inject
    Extraction extraction;

    @Test
    void mailboxMonitorOnlyRecordsExtractionThroughTheMailbox() {
        AgentInterceptorTest.LoggingInterceptor.INVOCATIONS.clear();
        var monitor = mailbox.agentMonitor();
        assertThat(mailbox.process("nested")).isEqualTo("nested");
        assertThat(monitor.successfulExecutions()).hasSize(1);
        var nested = monitor.successfulExecutions().getFirst().topLevelInvocations().nestedInvocations();
        assertThat(nested).hasSize(1);
        assertThat(nested.getFirst().nestedInvocations()).hasSize(2);
        monitor.clear();

        assertThat(extraction.extract("direct")).isEqualTo("direct");
        assertThat(AgentInterceptorTest.LoggingInterceptor.INVOCATIONS).containsExactly("log:summarize", "log:summarize");
        assertThat(monitor.successfulExecutions()).isEmpty();
    }

    @Test
    void directCallToRequestScopedLeafDoesNotNotifyTheWorkflowMonitor() {
        var request = Arc.container().requestContext();
        request.activate();
        try {
            var monitor = requestWorkflow.agentMonitor();
            assertThat(requestWorkflow.process("nested")).isEqualTo("nested");
            assertThat(monitor.successfulExecutions()).hasSize(1);
            monitor.clear();

            assertThat(requestSummary.summarize("direct")).isEqualTo("direct");
            assertThat(monitor.successfulExecutions()).isEmpty();
        } finally {
            request.terminate();
        }
    }

    @Test
    void directInjectionStillHasOneBean() {
        assertThat(summaries).hasSize(1);
    }
}
