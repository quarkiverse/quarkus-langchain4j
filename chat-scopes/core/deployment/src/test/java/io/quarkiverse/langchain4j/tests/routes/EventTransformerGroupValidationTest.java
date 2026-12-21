package io.quarkiverse.langchain4j.tests.routes;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.langchain4j.chatscopes.EventTransformer;
import io.quarkus.test.QuarkusExtensionTest;

public class EventTransformerGroupValidationTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class).addClasses(Html.class, Ansi.class,
                    Ambiguous.class))
            .assertException(t -> {
                Throwable cause = t;
                while (cause.getCause() != null && !cause.getMessage().contains("Ambiguous")) {
                    cause = cause.getCause();
                }
                Assertions.assertTrue(cause.getMessage().contains(
                        "Ambiguous event transformer group on class '" + Ambiguous.class.getName() + "'"),
                        cause.getMessage());
            });

    @EventTransformer("html")
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ ElementType.METHOD, ElementType.TYPE })
    public @interface Html {
    }

    @EventTransformer("ansi")
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ ElementType.METHOD, ElementType.TYPE })
    public @interface Ansi {
    }

    @Html
    @Ansi
    public static class Ambiguous {
        public String transform(String value) {
            return value;
        }
    }

    @Test
    void test() {
        // Should not be called
    }
}
