package io.quarkiverse.langchain4j.tests.routes;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.langchain4j.chatscopes.ChatRouteConstants;
import io.quarkiverse.langchain4j.chatscopes.ChatRouteContext;
import io.quarkiverse.langchain4j.chatscopes.ErrorEvent;
import io.quarkiverse.langchain4j.chatscopes.EventTransformer;
import io.quarkiverse.langchain4j.chatscopes.EventType;
import io.quarkiverse.langchain4j.chatscopes.MessageEvent;
import io.quarkiverse.langchain4j.chatscopes.ThinkingEvent;
import io.quarkiverse.langchain4j.chatscopes.internal.EventTransformerRecorder;
import io.quarkiverse.langchain4j.chatscopes.internal.ServerChatRouteContext;
import io.quarkiverse.langchain4j.chatscopes.spi.ConnectorContext;
import io.quarkus.arc.Arc;
import io.quarkus.test.QuarkusExtensionTest;

public class EventTransformerTest {
    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(
                    () -> ShrinkWrap.create(JavaArchive.class).addClasses(HtmlTransformers.class,
                            ErrorTransformers.class, AnsiTransformer.class, AnsiTransformers.class, Alert.class,
                            Customer.class, CustomerCard.class, AlertTransformers.class, Banner.class,
                            BannerEvent.class));

    @EventType("alert")
    public record Alert(String text) {
    }

    @EventType("customer")
    public record Customer(String name) {
    }

    @EventType("customer-card")
    public record CustomerCard(String html) {
    }

    @EventType("banner")
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ ElementType.TYPE, ElementType.PARAMETER, ElementType.METHOD })
    public @interface BannerEvent {
    }

    @BannerEvent
    public record Banner(String text) {
    }

    /**
     * The accepted event type comes from the parameter class: directly or through a meta-annotation.
     */
    @EventTransformer("alerts")
    public static class AlertTransformers {

        public String alertText(Alert alert) {
            return "alert:" + alert.text();
        }

        public String bannerText(Banner banner) {
            return "banner:" + banner.text();
        }
    }

    /**
     * Every public method with one parameter and a return value is a transformer of group "html".
     */
    @EventTransformer("html")
    public static class HtmlTransformers {

        @MessageEvent
        public String toHtml(String markdown) {
            return "<p>" + markdown + "</p>";
        }

        public CustomerCard card(@EventType("customer") Customer customer) {
            return new CustomerCard("<b>" + customer.name() + "</b>");
        }

        public String dropThinking(@ThinkingEvent String thinking) {
            return null;
        }

        public String upper(@EventType("note") String note) {
            return note.toUpperCase();
        }

        // not a transformer: no parameter
        public String name() {
            return "html";
        }
    }

    /**
     * Only the annotated method is a transformer.
     */
    @ApplicationScoped
    public static class ErrorTransformers {

        @EventTransformer("html")
        public Alert toAlert(@ErrorEvent String error) {
            return new Alert("alert:" + error);
        }

        // not a transformer: not annotated
        public String other(String value) {
            return value;
        }
    }

    @EventTransformer("ansi")
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ ElementType.METHOD, ElementType.TYPE })
    public @interface AnsiTransformer {
    }

    @AnsiTransformer
    public static class AnsiTransformers {
        @MessageEvent
        public String toAnsi(String markdown) {
            return "\u001B[1m" + markdown + "\u001B[0m";
        }
    }

    record Sent(String type, Object data) {
    }

    static class RecordingConnector implements ConnectorContext, ConnectorContext.ConnectorResponse {
        final List<Sent> sent = new ArrayList<>();

        @Override
        public String name() {
            return "test";
        }

        @Override
        public ChatRouteContext.Request request() {
            return new ChatRouteContext.Request() {
                @Override
                public String userMessage() {
                    return null;
                }

                @Override
                public <T> T data(String key, Type type) {
                    return null;
                }
            };
        }

        @Override
        public ConnectorResponse response() {
            return this;
        }

        @Override
        public void event(String eventType, Object data) {
            sent.add(new Sent(eventType, data));
        }

        @Override
        public void completed(String scopeId) {
        }

        @Override
        public void failed(String msg) {
        }
    }

    static List<Sent> send(String group, String eventType, Object data) {
        RecordingConnector connector = new RecordingConnector();
        ServerChatRouteContext context = new ServerChatRouteContext(connector);
        context.pushTransformers(EventTransformerRecorder.repository(group));
        context.response().event(eventType, data);
        return connector.sent;
    }

    @Test
    public void testClassLevelTransformer() {
        Assertions.assertEquals(List.of(new Sent(ChatRouteConstants.MESSAGE, "<p>hello</p>")),
                send("html", ChatRouteConstants.MESSAGE, "hello"));
    }

    @Test
    public void testEventTypeFromParameterAnnotationAndReturnClass() {
        Assertions.assertEquals(List.of(new Sent("customer-card", new CustomerCard("<b>Bill</b>"))),
                send("html", "customer", new Customer("Bill")));
    }

    @Test
    public void testMethodLevelTransformerChangesEventType() {
        Assertions.assertEquals(List.of(new Sent("alert", new Alert("alert:boom"))),
                send("html", ChatRouteConstants.ERROR, "boom"));
    }

    @Test
    public void testInputEventTypeFromParameterClass() {
        Assertions.assertEquals(List.of(new Sent("alert", "alert:hi")), send("alerts", "alert", new Alert("hi")));
    }

    @Test
    public void testInputEventTypeFromParameterClassMetaAnnotation() {
        Assertions.assertEquals(List.of(new Sent("banner", "banner:hi")), send("alerts", "banner", new Banner("hi")));
    }

    @Test
    public void testOutputEventTypeDefaultsToInput() {
        Assertions.assertEquals(List.of(new Sent("note", "HELLO")), send("html", "note", "hello"));
    }

    @Test
    public void testNullDropsEvent() {
        Assertions.assertEquals(List.of(), send("html", ChatRouteConstants.THINKING, "hmm"));
    }

    @Test
    public void testUnmatchedEventPassesThrough() {
        Assertions.assertEquals(List.of(new Sent(ChatRouteConstants.CONSOLE, "raw")),
                send("html", ChatRouteConstants.CONSOLE, "raw"));
    }

    @Test
    public void testMetaAnnotationGroup() {
        Assertions.assertEquals(List.of(new Sent(ChatRouteConstants.MESSAGE, "\u001B[1mhello\u001B[0m")),
                send("ansi", ChatRouteConstants.MESSAGE, "hello"));
    }

    @Test
    public void testDefaultScopeIsSingleton() {
        Assertions.assertEquals(Singleton.class, Arc.container().instance(HtmlTransformers.class).getBean().getScope());
        Assertions.assertEquals(ApplicationScoped.class,
                Arc.container().instance(ErrorTransformers.class).getBean().getScope());
    }
}
