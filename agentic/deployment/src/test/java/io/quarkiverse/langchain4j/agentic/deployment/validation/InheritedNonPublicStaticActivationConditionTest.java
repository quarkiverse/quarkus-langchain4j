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
 * langchain4j-agentic collects the activation conditions of an agent on its supertypes too, but only the public
 * static ones, so it would ignore a private static condition of a parent interface as it does on the agent itself:
 * the build rejects it. To be removed with the check, when langchain4j-agentic finds the non-public static helpers.
 */
public class InheritedNonPublicStaticActivationConditionTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .assertException(new Consumer<Throwable>() {
                @Override
                public void accept(Throwable throwable) {
                    assertThat(throwable).isInstanceOf(IllegalConfigurationException.class)
                            .hasMessageContaining("'polite'")
                            .hasMessageContaining("is static but not public");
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
        private static boolean polite(@V("name") String name) {
            return !name.startsWith("!");
        }
    }

    public interface Greeting extends Polite {
        @SequenceAgent(outputKey = "greeting", subAgents = Greeter.class)
        String greet(@V("name") String name);
    }
}
