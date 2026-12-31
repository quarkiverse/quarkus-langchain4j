package io.quarkiverse.langchain4j.vertexai.gemini.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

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
import io.quarkiverse.langchain4j.auth.ModelAuthProvider;
import io.quarkiverse.langchain4j.mockapi.CapturedRequest;
import io.quarkiverse.langchain4j.mockapi.ChatReply;
import io.quarkiverse.langchain4j.mockapi.MockModelServer;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * The model id is part of the Vertex AI request path, so a {@code modelName} carried by the {@link ChatRequest} (set
 * programmatically or by a {@code ChatRequestTransformer}) has to be honoured there, like langchain4j's own Gemini
 * client does, instead of silently falling back to the configured model.
 */
public class VertexAiGeminiRequestModelNameTest {

    private static final String CONFIGURED_MODEL_ID = "gemini-3-flash-preview";
    private static final String REQUEST_MODEL_ID = "gemini-3-pro-preview";
    private static final String MODELS = "/vertexai-gemini/v1/projects/my-project/locations/europe-west1/publishers/google/models/";

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideConfigKey("quarkus.langchain4j.vertexai.gemini.project-id", "my-project")
            .overrideConfigKey("quarkus.langchain4j.vertexai.gemini.location", "europe-west1")
            .overrideRuntimeConfigKey("quarkus.langchain4j.vertexai.gemini.chat-model.model-id", CONFIGURED_MODEL_ID);

    @Inject
    ChatModel chatModel;

    @Inject
    StreamingChatModel streamingChatModel;

    @Inject
    MockModelServer mock;

    @BeforeEach
    void reset() {
        mock.reset();
        mock.chat().reply(ChatReply.text("Hi").usage(1, 1));
    }

    @Test
    void blockingRequestModelNameIsUsed() {
        ChatResponse response = chatModel.chat(requestFor(REQUEST_MODEL_ID));

        assertThat(response.aiMessage().text()).isEqualTo("Hi");
        assertThat(response.metadata().modelName()).isEqualTo(REQUEST_MODEL_ID);
        CapturedRequest r = mock.chat().singleRequest();
        assertThat(r.path()).isEqualTo(MODELS + REQUEST_MODEL_ID + ":generateContent");
        assertThat(r.asChat().modelName()).isEqualTo(REQUEST_MODEL_ID);
    }

    @Test
    void streamingRequestModelNameIsUsed() throws Exception {
        ChatResponse response = streamChat(requestFor(REQUEST_MODEL_ID));

        assertThat(response.aiMessage().text()).isEqualTo("Hi");
        CapturedRequest r = mock.chat().singleRequest();
        assertThat(r.path()).isEqualTo(MODELS + REQUEST_MODEL_ID + ":streamGenerateContent");
        assertThat(r.asChat().modelName()).isEqualTo(REQUEST_MODEL_ID);
    }

    @Test
    void requestWithoutModelNameUsesTheConfiguredModel() throws Exception {
        ChatResponse response = chatModel.chat(requestFor(null));
        assertThat(response.metadata().modelName()).isEqualTo(CONFIGURED_MODEL_ID);
        assertThat(mock.chat().singleRequest().path()).isEqualTo(MODELS + CONFIGURED_MODEL_ID + ":generateContent");

        mock.reset();
        mock.chat().reply(ChatReply.text("Hi").usage(1, 1));
        streamChat(requestFor(null));
        assertThat(mock.chat().singleRequest().path()).isEqualTo(MODELS + CONFIGURED_MODEL_ID + ":streamGenerateContent");
    }

    private static ChatRequest requestFor(String modelName) {
        return ChatRequest.builder()
                .messages(UserMessage.from("hello"))
                .modelName(modelName)
                .build();
    }

    private ChatResponse streamChat(ChatRequest request) throws Exception {
        CompletableFuture<ChatResponse> response = new CompletableFuture<>();
        streamingChatModel.chat(request, new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String partialResponse) {
            }

            @Override
            public void onCompleteResponse(ChatResponse completeResponse) {
                response.complete(completeResponse);
            }

            @Override
            public void onError(Throwable error) {
                response.completeExceptionally(error);
            }
        });
        return response.get(30, TimeUnit.SECONDS);
    }

    @Singleton
    public static class DummyAuthProvider implements ModelAuthProvider {

        @Override
        public String getAuthorization(Input input) {
            return "Bearer somekey";
        }
    }
}
