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
import dev.langchain4j.model.chat.request.ChatRequestParameters;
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
    void perRequestValuesOverrideConfiguredOnes() {

        ChatRequest request = chatRequest(perRequestParams());

        chatModel.chat(request);

        JsonNode requestBody = mock.chat()
                .singleRequest()
                .bodyAsJson();

        assertPerRequestParams(requestBody);
    }

    @Test
    void streamingModelAlsoHonorsPerRequestValues() throws Exception {

        ChatRequest request = chatRequest(perRequestParams());

        ChatResponse response = streamingChat(request);

        assertThat(response.aiMessage().text())
                .isEqualTo("ok");

        JsonNode requestBody = mock.chat()
                .singleRequest()
                .bodyAsJson();

        assertPerRequestParams(requestBody);
    }

    @Test
    void perRequestReasoningEffortAloneKeepsConfiguredSamplingParams() {

        OpenAiChatRequestParameters parameters = OpenAiChatRequestParameters.builder()
                .reasoningEffort("low")
                .build();

        ChatRequest request = chatRequest(parameters);

        chatModel.chat(request);

        JsonNode requestBody = mock.chat()
                .singleRequest()
                .bodyAsJson();

        assertThat(requestBody.get("temperature").doubleValue())
                .isEqualTo(0.3);
        assertThat(requestBody.get("top_p").doubleValue())
                .isEqualTo(0.8);
        assertThat(requestBody.get("reasoning_effort").stringValue())
                .isEqualTo("low");
    }

    @Test
    void genericParametersKeepConfiguredReasoningEffort() {

        ChatRequestParameters parameters = ChatRequestParameters.builder()
                .temperature(1.1)
                .topP(0.5)
                .build();

        ChatRequest request = chatRequest(parameters);

        chatModel.chat(request);

        JsonNode requestBody = mock.chat()
                .singleRequest()
                .bodyAsJson();

        assertThat(requestBody.get("temperature").doubleValue())
                .isEqualTo(1.1);
        assertThat(requestBody.get("top_p").doubleValue())
                .isEqualTo(0.5);
        assertThat(requestBody.get("reasoning_effort").stringValue())
                .isEqualTo("medium");
    }

    @Test
    void requestSeedOverridesConfiguredSeed() {
        chatModel.chat(chatRequest(OpenAiChatRequestParameters.builder().seed(7).build()));

        assertThat(mock.chat().singleRequest().bodyAsJson().get("seed").intValue()).isEqualTo(7);
    }

    @Test
    void streamingRequestSeedOverridesConfiguredSeed() throws Exception {
        streamingChat(chatRequest(OpenAiChatRequestParameters.builder().seed(7).build()));

        assertThat(mock.chat().singleRequest().bodyAsJson().get("seed").intValue()).isEqualTo(7);
    }

    private static void assertSamplingParams(JsonNode requestBody) {
        assertThat(requestBody.get("temperature").doubleValue()).isEqualTo(0.3);
        assertThat(requestBody.get("top_p").doubleValue()).isEqualTo(0.8);
        assertThat(requestBody.get("reasoning_effort").stringValue()).isEqualTo("medium");
        assertThat(requestBody.get("seed").intValue()).isEqualTo(42);
    }

    private static void assertPerRequestParams(JsonNode requestBody) {
        assertThat(requestBody.get("temperature").doubleValue())
                .isEqualTo(1.1);
        assertThat(requestBody.get("top_p").doubleValue())
                .isEqualTo(0.5);
        assertThat(requestBody.get("reasoning_effort").stringValue())
                .isEqualTo("high");
    }

    private static OpenAiChatRequestParameters perRequestParams() {
        return OpenAiChatRequestParameters.builder()
                .temperature(1.1)
                .topP(0.5)
                .reasoningEffort("high")
                .build();
    }

    private static ChatRequest chatRequest(ChatRequestParameters parameters) {
        return ChatRequest.builder()
                .messages(UserMessage.from("hello"))
                .parameters(parameters)
                .build();
    }

    private ChatResponse streamingChat(ChatRequest request) throws Exception {

        CompletableFuture<ChatResponse> done = new CompletableFuture<>();

        streamingChatModel.chat(request, new StreamingChatResponseHandler() {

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

        return done.get(1, TimeUnit.MINUTES);
    }
}
