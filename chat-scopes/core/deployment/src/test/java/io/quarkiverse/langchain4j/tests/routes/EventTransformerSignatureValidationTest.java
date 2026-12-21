package io.quarkiverse.langchain4j.tests.routes;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.langchain4j.chatscopes.EventTransformer;
import io.quarkus.test.QuarkusExtensionTest;

public class EventTransformerSignatureValidationTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class).addClasses(TwoParameters.class))
            .assertException(t -> {
                Throwable cause = t;
                while (cause.getCause() != null && !cause.getMessage().contains("exactly one parameter")) {
                    cause = cause.getCause();
                }
                Assertions.assertTrue(cause.getMessage().contains(
                        "method 'transform' of class '" + TwoParameters.class.getName()
                                + "' must take exactly one parameter"),
                        cause.getMessage());
            });

    public static class TwoParameters {
        @EventTransformer("html")
        public String transform(String first, String second) {
            return first + second;
        }
    }

    @Test
    void test() {
        // Should not be called
    }
}
