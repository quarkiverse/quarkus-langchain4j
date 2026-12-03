package io.quarkiverse.langchain4j.agentic.deployment.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.function.Consumer;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.ActivationCondition;
import dev.langchain4j.agentic.declarative.SequenceAgent;
import dev.langchain4j.service.IllegalConfigurationException;
import dev.langchain4j.service.V;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * An {@code @ActivationCondition} with a value names the sub-agents of a conditional agent that it activates, so it
 * is rejected on any other agent, here a sequence.
 */
public class ValueOnNonConditionalAgentActivationConditionTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .assertException(new Consumer<Throwable>() {
                @Override
                public void accept(Throwable throwable) {
                    assertThat(throwable).isInstanceOf(IllegalConfigurationException.class)
                            .hasMessageContaining("names the sub-agents it activates")
                            .hasMessageContaining("'allowed'")
                            .hasMessageContaining("is not a @ConditionalAgent");
                }
            });

    @Test
    public void test() {
        fail("should never be called");
    }

    public static class Greeter {
        @Agent(description = "Greets", outputKey = "greeting")
        public static String greet(@V("name") String name) {
            return "Hello " + name;
        }
    }

    public interface Greeting {
        @SequenceAgent(outputKey = "greeting", subAgents = Greeter.class)
        String greet(@V("name") String name);

        @ActivationCondition(Greeter.class)
        static boolean allowed(@V("name") String name) {
            return !name.isEmpty();
        }
    }
}
