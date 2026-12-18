package io.quarkiverse.langchain4j.tests.routes;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.langchain4j.chatscopes.ChatRoute;
import io.quarkiverse.langchain4j.chatscopes.ChatRouteConstants;
import io.quarkiverse.langchain4j.chatscopes.ChatRouteContext;
import io.quarkiverse.langchain4j.chatscopes.ErrorEvent;
import io.quarkiverse.langchain4j.chatscopes.EventTransformer;
import io.quarkiverse.langchain4j.chatscopes.LocalChatRoutes;
import io.quarkus.test.QuarkusExtensionTest;
import io.vertx.mutiny.core.Promise;

/**
 * The groups configured for a connector are applied in addition to the default groups, and take precedence.
 */
public class EventTransformerConnectorGroupsTest {
    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class).addClasses(Route.class,
                    GlobalTransformers.class, HtmlTransformers.class, AnsiTransformers.class))
            .overrideConfigKey("quarkus.chatroutes.transformers", "ansi")
            .overrideConfigKey("quarkus.chatroutes.transformers.local", "html")
            .overrideConfigKey("quarkus.chatroutes.transformers.ssh", "ansi");

    public static class Route {
        @ChatRoute("hello")
        public String hello(ChatRouteContext context) {
            context.response().error("oops");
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

        public String ansiError(@ErrorEvent String error) {
            return "ansi:" + error;
        }
    }

    @Inject
    LocalChatRoutes.Client client;

    Map<String, List<Object>> events(String route) {
        Map<String, List<Object>> events = new ConcurrentHashMap<>();
        Promise<Void> promise = Promise.promise();
        try (LocalChatRoutes.Session session = client.builder().defaultHandler((event, data) -> {
            events.computeIfAbsent(event, k -> new ArrayList<>()).add(data);
            if (event.equals(ChatRouteConstants.MESSAGE)) {
                promise.tryComplete();
            }
        }).connect(route)) {
            session.chat("hi");
            promise.future().await().atMost(Duration.ofSeconds(5));
        }
        return events;
    }

    @Test
    public void testConnectorGroups() {
        // LocalChatRoutes is served by the "local" connector
        Map<String, List<Object>> events = events("hello");
        // both groups transform messages: the group of the connector wins
        Assertions.assertEquals(List.of("html:hello"), events.get(ChatRouteConstants.MESSAGE));
        // only the default group transforms errors: it still applies
        Assertions.assertEquals(List.of("ansi:oops"), events.get(ChatRouteConstants.ERROR));
    }
}
