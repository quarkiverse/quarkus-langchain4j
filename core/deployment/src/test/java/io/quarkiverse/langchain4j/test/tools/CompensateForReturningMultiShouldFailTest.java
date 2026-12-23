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
import io.smallrye.mutiny.Multi;

/**
 * A {@code @CompensateFor} method returning a {@code Multi} is rejected at build time: nothing would subscribe to it,
 * so the tool would never be compensated.
 */
public class CompensateForReturningMultiShouldFailTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .assertException(new Consumer<Throwable>() {
                @Override
                public void accept(Throwable throwable) {
                    assertThat(throwable).isInstanceOf(DeploymentException.class)
                            .hasMessageContaining("@CompensateFor(\"credit\") on method '" + Accounts.class.getName()
                                    + "#uncredit' returns a Multi");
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
        public Multi<String> uncredit(int amount) {
            return Multi.createFrom().item("uncredited " + amount);
        }
    }
}
