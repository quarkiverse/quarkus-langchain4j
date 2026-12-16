package io.quarkiverse.langchain4j.tests.routes;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.langchain4j.chatscopes.ChatRoute;
import io.quarkiverse.langchain4j.chatscopes.EventTransformer;
import io.quarkiverse.langchain4j.chatscopes.LocalChatRoutes;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.mutiny.core.Promise;

/**
 * Only the configured groups are applied, and the group listed first wins.
 */
public class EventTransformerGroupsConfigTest {
    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class).addClasses(Route.class,
                    GlobalTransformers.class, HtmlTransformers.class, AnsiTransformers.class))
            .overrideConfigKey("quarkus.chatroutes.event-transformer-groups", "ansi,html");

    public static class Route {
        @ChatRoute("hello")
        public String hello() {
            return "hello";
        }
    }

    @EventTransformer
    public static class GlobalTransformers {
        public String global(String message) {
            return "global:" + message;
        }
    }

    @EventTransformer("html")
    public static class HtmlTransformers {
        public String html(String message) {
            return "html:" + message;
        }
    }

    @EventTransformer("ansi")
    public static class AnsiTransformers {
        public String ansi(String message) {
            return "ansi:" + message;
        }
    }

    @Inject
    LocalChatRoutes.Client client;

    List<Object> messages(String route) {
        List<Object> messages = new ArrayList<>();
        Promise<Void> promise = Promise.promise();
        try (LocalChatRoutes.Session session = client.builder().messageHandler(message -> {
            messages.add(message);
            promise.tryComplete();
        }).connect(route)) {
            session.chat("hi");
            promise.future().await().atMost(Duration.ofSeconds(5));
        }
        return messages;
    }

    @Test
    public void testConfiguredGroups() {
        Assertions.assertEquals(List.of("ansi:hello"), messages("hello"));
    }
}
