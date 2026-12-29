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
 * A {@code @CompensateFor} method naming a tool that its class does not declare is rejected at build time, instead
 * of never being invoked.
 */
public class CompensateForUnknownToolShouldFailTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .assertException(new Consumer<Throwable>() {
                @Override
                public void accept(Throwable throwable) {
                    assertThat(throwable).isInstanceOf(DeploymentException.class)
                            .hasMessageContaining("@CompensateFor(\"debit\") on method '" + Accounts.class.getName()
                                    + "#undebit' references tool 'debit'");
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

        @CompensateFor("debit")
        public void undebit(int amount) {
        }
    }
}
