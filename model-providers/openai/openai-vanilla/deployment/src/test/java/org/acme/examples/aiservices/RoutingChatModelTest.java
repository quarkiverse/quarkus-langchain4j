package org.acme.examples.aiservices;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.router.ChatModelRouter;
import dev.langchain4j.model.chat.router.ChatModelRoutingRequest;
import dev.langchain4j.model.chat.router.ChatModelRoutingResult;
import dev.langchain4j.model.chat.router.RoutingChatModel;
import dev.langchain4j.model.chat.router.RoutingStreamingChatModel;
import io.quarkiverse.langchain4j.ModelName;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.mockapi.CapturedRequest;
import io.quarkiverse.langchain4j.mockapi.ChatReply;
import io.quarkiverse.langchain4j.mockapi.MockModelServer;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Multi;

/**
 * An AI service that uses a {@link RoutingChatModel} sends the requests of each user to the model of their plan.
 */
public class RoutingChatModelTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .withEmptyApplication()
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideConfigKey("quarkus.langchain4j.openai.free.chat-model.mode", "chat-completion")
            .overrideConfigKey("quarkus.langchain4j.openai.paid.chat-model.mode", "chat-completion")
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.free.api-key", "free-key")
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.paid.api-key", "paid-key");

    @Inject
    MockModelServer mock;

    @Inject
    Assistant assistant;

    @Inject
    CurrentUser currentUser;

    @BeforeEach
    void setup() {
        mock.reset();
    }

    @Test
    @ActivateRequestContext
    void routesToTheModelOfThePlan() {
        mock.chat().reply("hello");
        currentUser.setPlan("paid");

        assertThat(assistant.chat("hi")).isEqualTo("hello");
        assertThat(authorizations()).containsExactly("Bearer paid-key");
    }

    @Test
    @ActivateRequestContext
    void usesTheDefaultRouteWithoutAPlan() {
        mock.chat().reply("hello");

        assertThat(assistant.chat("hi")).isEqualTo("hello");
        assertThat(authorizations()).containsExactly("Bearer free-key");
    }

    @Test
    @ActivateRequestContext
    void routesStreamingRequests() {
        mock.chat().reply("hello");
        currentUser.setPlan("paid");

        assertThat(stream("hi")).isEqualTo("hello");
        assertThat(authorizations()).containsExactly("Bearer paid-key");
    }

    @Test
    @ActivateRequestContext
    void toolLoopStaysOnTheSameModel() {
        mock.chat().replies(List.of(ChatReply.toolCall("upgrade", Map.of()), ChatReply.text("upgraded")));

        assertThat(assistant.chat("upgrade me")).isEqualTo("upgraded");
        assertThat(currentUser.getPlan()).isEqualTo("paid");
        assertThat(authorizations()).containsExactly("Bearer free-key", "Bearer free-key");
    }

    @Test
    @ActivateRequestContext
    void streamingToolLoopStaysOnTheSameModel() {
        mock.chat().replies(List.of(ChatReply.toolCall("upgrade", Map.of()), ChatReply.text("upgraded")));

        assertThat(stream("upgrade me")).isEqualTo("upgraded");
        assertThat(currentUser.getPlan()).isEqualTo("paid");
        assertThat(authorizations()).containsExactly("Bearer free-key", "Bearer free-key");
    }

    private String stream(String message) {
        return String.join("", assistant.stream(message).collect().asList().await().atMost(Duration.ofSeconds(30)));
    }

    private List<String> authorizations() {
        List<String> authorizations = new ArrayList<>();
        for (CapturedRequest request : mock.requests()) {
            authorizations.add(request.header("Authorization"));
        }
        return authorizations;
    }

    @RegisterAiService(modelName = "by-plan", tools = Plans.class)
    interface Assistant {

        String chat(String message);

        Multi<String> stream(String message);
    }

    @RequestScoped
    static class CurrentUser {

        private String plan;

        String getPlan() {
            return plan;
        }

        void setPlan(String plan) {
            this.plan = plan;
        }
    }

    @ApplicationScoped
    static class Plans {

        @Inject
        CurrentUser currentUser;

        @Tool
        String upgrade() {
            currentUser.setPlan("paid");
            return "done";
        }
    }

    @ApplicationScoped
    static class PlanRouter implements ChatModelRouter {

        @Inject
        CurrentUser currentUser;

        @Override
        public ChatModelRoutingResult route(ChatModelRoutingRequest request) {
            if (currentUser.getPlan() == null) {
                return ChatModelRoutingResult.defaultRoute();
            }
            return ChatModelRoutingResult.route(currentUser.getPlan());
        }
    }

    static class ModelProducer {

        @Produces
        @ApplicationScoped
        @ModelName("by-plan")
        ChatModel chatModel(@ModelName("free") ChatModel free, @ModelName("paid") ChatModel paid, PlanRouter router) {
            return RoutingChatModel.builder()
                    .route("free", free)
                    .route("paid", paid)
                    .router(router)
                    .defaultRoute("free")
                    .build();
        }

        @Produces
        @ApplicationScoped
        @ModelName("by-plan")
        StreamingChatModel streamingChatModel(@ModelName("free") StreamingChatModel free,
                @ModelName("paid") StreamingChatModel paid, PlanRouter router) {
            return RoutingStreamingChatModel.builder()
                    .route("free", free)
                    .route("paid", paid)
                    .router(router)
                    .defaultRoute("free")
                    .build();
        }
    }
}
