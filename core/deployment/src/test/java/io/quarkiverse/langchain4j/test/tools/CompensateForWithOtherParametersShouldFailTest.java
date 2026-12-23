package io.quarkiverse.langchain4j.test.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.function.Consumer;

import jakarta.enterprise.inject.spi.DeploymentException;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.CompensateFor;
import dev.langchain4j.agent.tool.Tool;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A {@code @CompensateFor} method takes the parameters of its tool, or the {@code ToolExecution} to compensate: any
 * other parameter list is rejected at build time.
 */
public class CompensateForWithOtherParametersShouldFailTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .assertException(new Consumer<Throwable>() {
                @Override
                public void accept(Throwable throwable) {
                    assertThat(throwable).isInstanceOf(DeploymentException.class)
                            .hasMessageContaining("@CompensateFor(\"credit\") on method '" + Accounts.class.getName()
                                    + "#uncredit' must have the same parameter types as tool 'credit'");
                }
            });

    @Test
    void test() {
        fail("Should not be called");
    }

    public static class Accounts {

        @Tool("credits an account")
        public String credit(int amount) {
            return "credited " + amount;
        }

        @CompensateFor("credit")
        public void uncredit(String account) {
        }
    }
}
