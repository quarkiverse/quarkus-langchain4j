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
 * langchain4j-agentic collects the activation conditions of an agent on its supertypes too, so a condition without a
 * value inherited from a parent interface and another one declared by the agent are two conditions for one agent.
 */
public class InheritedNoValueActivationConditionsTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .assertException(new Consumer<Throwable>() {
                @Override
                public void accept(Throwable throwable) {
                    assertThat(throwable).isInstanceOf(IllegalConfigurationException.class)
                            .hasMessageContaining("Only one @ActivationCondition method without a value")
                            .hasMessageContaining("'named'")
                            .hasMessageContaining("'polite'");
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

    public interface Polite {
        @ActivationCondition
        static boolean polite(@V("name") String name) {
            return !name.startsWith("!");
        }
    }

    public interface Greeting extends Polite {
        @SequenceAgent(outputKey = "greeting", subAgents = Greeter.class)
        String greet(@V("name") String name);

        @ActivationCondition
        static boolean named(@V("name") String name) {
            return !name.isEmpty();
        }
    }
}
