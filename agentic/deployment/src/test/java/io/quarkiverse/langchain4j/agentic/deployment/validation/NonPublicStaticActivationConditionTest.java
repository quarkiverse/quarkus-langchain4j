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
 * langchain4j-agentic only finds the public static helpers, so it would ignore a static {@code @ActivationCondition}
 * that is not public, and the agent would always run: the build rejects it. To be removed with the check, when
 * langchain4j-agentic finds the non-public static helpers.
 */
public class NonPublicStaticActivationConditionTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .assertException(new Consumer<Throwable>() {
                @Override
                public void accept(Throwable throwable) {
                    assertThat(throwable).isInstanceOf(IllegalConfigurationException.class)
                            .hasMessageContaining("'allowed'")
                            .hasMessageContaining("is static but not public")
                            .hasMessageContaining("or an instance method if the class is a bean");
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

        @ActivationCondition
        static boolean allowed(@V("name") String name) {
            return !name.isEmpty();
        }
    }

    public interface Greeting {
        @SequenceAgent(outputKey = "greeting", subAgents = Greeter.class)
        String greet(@V("name") String name);
    }
}
