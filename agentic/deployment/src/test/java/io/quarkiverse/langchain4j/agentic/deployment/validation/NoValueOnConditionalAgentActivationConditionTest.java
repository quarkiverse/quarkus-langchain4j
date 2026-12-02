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
import dev.langchain4j.agentic.declarative.ConditionalAgent;
import dev.langchain4j.service.IllegalConfigurationException;
import dev.langchain4j.service.V;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * On a conditional agent every {@code @ActivationCondition} names the sub-agents it activates: one without a value,
 * which would be the condition of the conditional agent itself, is rejected.
 */
public class NoValueOnConditionalAgentActivationConditionTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .assertException(new Consumer<Throwable>() {
                @Override
                public void accept(Throwable throwable) {
                    assertThat(throwable).isInstanceOf(IllegalConfigurationException.class)
                            .hasMessageContaining("has no value")
                            .hasMessageContaining("'allowed'")
                            .hasMessageContaining("is a @ConditionalAgent");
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
        @ConditionalAgent(outputKey = "greeting", subAgents = Greeter.class)
        String greet(@V("name") String name);

        @ActivationCondition
        static boolean allowed(@V("name") String name) {
            return !name.isEmpty();
        }
    }
}
