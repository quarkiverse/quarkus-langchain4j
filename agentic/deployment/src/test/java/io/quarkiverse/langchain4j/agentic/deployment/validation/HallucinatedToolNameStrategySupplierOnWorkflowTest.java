package io.quarkiverse.langchain4j.agentic.deployment.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.HallucinatedToolNameStrategySupplier;
import dev.langchain4j.agentic.declarative.SequenceAgent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.service.IllegalConfigurationException;
import dev.langchain4j.service.V;
import io.quarkus.test.QuarkusExtensionTest;

public class HallucinatedToolNameStrategySupplierOnWorkflowTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class).addClasses(Workflow.class, Step.class))
            .assertException(throwable -> assertThat(throwable)
                    .isInstanceOf(IllegalConfigurationException.class)
                    .hasMessageContaining("HallucinatedToolNameStrategySupplier")
                    .hasMessageContaining("only to an AI agent"));

    public interface Workflow {

        @SequenceAgent(outputKey = "result", subAgents = Step.class)
        String process(@V("input") String input);

        @HallucinatedToolNameStrategySupplier
        static ToolExecutionResultMessage onUnknownTool(ToolExecutionRequest request) {
            return ToolExecutionResultMessage.from(request, "No such tool");
        }
    }

    public static class Step {

        @Agent(description = "Processes the input", outputKey = "result")
        public static String process(@V("input") String input) {
            return "done: " + input;
        }
    }

    @Test
    void test() {
        fail("Should not be called");
    }
}
