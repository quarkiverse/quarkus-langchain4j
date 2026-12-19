package io.quarkiverse.langchain4j.agentic.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.SequenceAgent;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import io.quarkiverse.langchain4j.ModelName;
import io.quarkus.arc.Arc;
import io.quarkus.test.QuarkusExtensionTest;

public class SubAgentLifecycleTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .withApplicationRoot(new Consumer<JavaArchive>() {
                @Override
                public void accept(JavaArchive jar) {
                    jar.addClass(Agents.EchoResponseChatModel.class);
                }
            })
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.echo.api-key", "unused")
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true");

    @Dependent
    @ModelName("echo")
    public static class EchoModel extends Agents.EchoResponseChatModel {
        static final AtomicInteger DESTROYED = new AtomicInteger();

        @PreDestroy
        void recordDestruction() {
            DESTROYED.incrementAndGet();
        }
    }

    public interface Echo {
        @ModelName("echo")
        @UserMessage("{{text}}")
        @Agent(outputKey = "echo")
        String echo(@V("text") String text);
    }

    @Dependent
    public interface Editor {
        @ModelName("echo")
        @UserMessage("{{echo}}")
        @Agent(outputKey = "result")
        String edit(@V("echo") String echo);
    }

    @RequestScoped
    public interface Workflow {
        @SequenceAgent(outputKey = "result", subAgents = { Echo.class, Editor.class })
        String run(@V("text") String text);
    }

    @Inject
    Workflow workflow;

    @Test
    void destroysBothLeafModelsWhenEachWorkflowInstanceIsDestroyed() {
        var request = Arc.container().requestContext();
        for (int i = 0; i < 2; i++) {
            request.activate();
            try {
                assertThat(workflow.run("one")).isEqualTo("one");
                assertThat(workflow.run("two")).isEqualTo("two");
                assertThat(EchoModel.DESTROYED).hasValue(2 * i);
            } finally {
                request.terminate();
            }
            assertThat(EchoModel.DESTROYED).hasValue(2 * (i + 1));
        }
    }
}
