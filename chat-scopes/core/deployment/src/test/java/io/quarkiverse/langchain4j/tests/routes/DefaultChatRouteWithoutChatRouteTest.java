package io.quarkiverse.langchain4j.tests.routes;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.langchain4j.chatscopes.ChatRoute;
import io.quarkiverse.langchain4j.chatscopes.DefaultChatRoute;
import io.quarkiverse.langchain4j.chatscopes.LocalChatRoutes;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.mutiny.core.Promise;

/**
 * A method annotated only with {@code @DefaultChatRoute}, without {@code @ChatRoute}, is still registered as a route
 * and used as the default route.
 */
public class DefaultChatRouteWithoutChatRouteTest {
    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(new Supplier<JavaArchive>() {
                @Override
                public JavaArchive get() {
                    return ShrinkWrap.create(JavaArchive.class).addClasses(Routes.class);
                }
            });

    public static class Routes {
        @DefaultChatRoute
        public String fallback(String userMessage) {
            return "default:" + userMessage;
        }

        @ChatRoute("other")
        public String other(String userMessage) {
            return "other:" + userMessage;
        }
    }

    @Inject
    LocalChatRoutes.Client client;

    List<String> chat(String route, boolean connectWithoutRoute) {
        final List<String> messages = new ArrayList<>();
        final Promise<Void> promise = Promise.promise();
        LocalChatRoutes.SessionBuilder builder = client.builder().messageHandler(new Consumer<String>() {
            @Override
            public void accept(String message) {
                messages.add(message);
                promise.tryComplete();
            }
        });
        try (LocalChatRoutes.Session session = connectWithoutRoute ? builder.connect() : builder.connect(route)) {
            session.chat("hi");
            promise.future().await().atMost(Duration.ofSeconds(5));
        }
        return messages;
    }

    @Test
    public void testDefaultRouteWithoutInitialRoute() {
        Assertions.assertEquals(List.of("default:hi"), chat(null, true));
        Assertions.assertEquals(List.of("default:hi"), chat(null, false));
    }

    @Test
    public void testDefaultRouteByGeneratedName() {
        Assertions.assertEquals(List.of("default:hi"),
                chat(Routes.class.getName() + "::fallback", false));
    }

    @Test
    public void testOtherRouteStillWorks() {
        Assertions.assertEquals(List.of("other:hi"), chat("other", false));
    }
}
