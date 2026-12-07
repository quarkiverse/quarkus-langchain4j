package io.quarkiverse.langchain4j.azure.openai.test;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import io.quarkiverse.langchain4j.mockapi.MockModelServer;
import io.quarkus.test.QuarkusExtensionTest;
import tools.jackson.databind.JsonNode;

public class AzureOpenAiChatModelExplicitSamplingParamsTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.api-key", "whatever")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.chat-model.temperature", "0.3")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.chat-model.top-p", "0.8")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.chat-model.reasoning-effort", "medium")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.chat-model.seed", "42");

    @Inject
    ChatModel chatModel;

    @Inject
    StreamingChatModel streamingChatModel;

    @Inject
    MockModelServer mock;

    @BeforeEach
    void reset() {
        mock.reset();
        mock.chat().reply("ok");
    }

    @Test
    void explicitlyConfiguredValuesAreSent() {
        chatModel.chat("hello");

        assertSamplingParams(mock.chat().singleRequest().bodyAsJson());
    }

    @Test
    void streamingModelAlsoSendsThem() throws Exception {
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();
        streamingChatModel.chat("hello", new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String token) {
            }

            @Override
            public void onError(Throwable error) {
                done.completeExceptionally(error);
            }

            @Override
            public void onCompleteResponse(ChatResponse response) {
                done.complete(response);
            }
        });
        assertThat(done.get(1, TimeUnit.MINUTES).aiMessage().text()).isEqualTo("ok");

        JsonNode requestBody = mock.chat().singleRequest().bodyAsJson();
        assertThat(requestBody.get("stream").booleanValue()).isTrue();
        assertSamplingParams(requestBody);
    }

    @Test
    void requestSeedOverridesConfiguredSeed() {
        chatModel.chat(requestWithSeed(7));

        assertThat(mock.chat().singleRequest().bodyAsJson().get("seed").intValue()).isEqualTo(7);
    }

    @Test
    void streamingRequestSeedOverridesConfiguredSeed() throws Exception {
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();
        streamingChatModel.chat(requestWithSeed(7), new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String token) {
            }

            @Override
            public void onError(Throwable error) {
                done.completeExceptionally(error);
            }

            @Override
            public void onCompleteResponse(ChatResponse response) {
                done.complete(response);
            }
        });
        done.get(1, TimeUnit.MINUTES);

        assertThat(mock.chat().singleRequest().bodyAsJson().get("seed").intValue()).isEqualTo(7);
    }

    private static ChatRequest requestWithSeed(int seed) {
        return ChatRequest.builder()
                .messages(UserMessage.from("hello"))
                .parameters(OpenAiChatRequestParameters.builder().seed(seed).build())
                .build();
    }

    private static void assertSamplingParams(JsonNode requestBody) {
        assertThat(requestBody.get("temperature").doubleValue()).isEqualTo(0.3);
        assertThat(requestBody.get("top_p").doubleValue()).isEqualTo(0.8);
        assertThat(requestBody.get("reasoning_effort").stringValue()).isEqualTo("medium");
        assertThat(requestBody.get("seed").intValue()).isEqualTo(42);
    }
}
