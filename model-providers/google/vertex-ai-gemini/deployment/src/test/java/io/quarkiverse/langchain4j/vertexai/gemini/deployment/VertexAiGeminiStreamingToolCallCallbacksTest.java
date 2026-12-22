package io.quarkiverse.langchain4j.vertexai.gemini.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteToolCall;
import dev.langchain4j.model.chat.response.PartialToolCall;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import io.quarkiverse.langchain4j.auth.ModelAuthProvider;
import io.quarkiverse.langchain4j.mockapi.MockModelServer;
import io.quarkiverse.langchain4j.mockapi.RawResponse;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * The Quarkus Gemini streaming model must report every streamed function call through the typed
 * {@link StreamingChatResponseHandler#onCompleteToolCall(CompleteToolCall)} callback, as langchain4j's own
 * {@code GeminiService} does, and not only on the final {@link ChatResponse}. Gemini never streams function-call
 * arguments token by token (every {@code functionCall} part carries a complete {@code args} object), so there is no
 * partial tool call to report - again as upstream.
 */
public class VertexAiGeminiStreamingToolCallCallbacksTest {

    private static final String CHAT_MODEL_ID = "gemini-3-flash-preview";
    private static final String STREAM_PATH = String.format(
            "/vertexai-gemini/v1/projects/mock-project/locations/us-central1/publishers/google/models/%s:streamGenerateContent",
            CHAT_MODEL_ID);

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideRuntimeConfigKey("quarkus.langchain4j.vertexai.gemini.chat-model.model-id", CHAT_MODEL_ID);

    @Inject
    StreamingChatModel streamingChatModel;

    @Inject
    MockModelServer mock;

    @BeforeEach
    void setUp() {
        mock.reset();
    }

    @Test
    void reportsEachStreamedFunctionCallBeforeTheCompleteResponse() throws Exception {
        // a text frame, then a frame carrying two function calls, then a frame with two more (one per Gemini shape)
        mock.raw().on("POST", STREAM_PATH)
                .replies(RawResponse.of(200, Map.of("Content-Type", "text/event-stream"),
                        """
                                data: {"candidates":[{"content":{"role":"model","parts":[{"text":"Let me check."}]}}]}

                                data: {"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"getWeather","args":{"city":"Paris"}},"thoughtSignature":"sig-1"},{"functionCall":{"name":"getTime","args":{"zone":"Europe/Paris"}},"thoughtSignature":"sig-2"}]}}]}

                                data: {"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"getNews","args":{"topic":"weather"}},"thoughtSignature":"sig-3"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":1,"candidatesTokenCount":2,"totalTokenCount":3}}

                                """));

        List<String> events = new CopyOnWriteArrayList<>();
        List<PartialToolCall> partialToolCalls = new CopyOnWriteArrayList<>();
        List<CompleteToolCall> completeToolCalls = new CopyOnWriteArrayList<>();
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();

        streamingChatModel.chat("weather, time and news?", new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String partialResponse) {
                events.add("partialResponse");
            }

            @Override
            public void onPartialToolCall(PartialToolCall partialToolCall) {
                events.add("partialToolCall");
                partialToolCalls.add(partialToolCall);
            }

            @Override
            public void onCompleteToolCall(CompleteToolCall completeToolCall) {
                events.add("completeToolCall");
                completeToolCalls.add(completeToolCall);
            }

            @Override
            public void onCompleteResponse(ChatResponse completeResponse) {
                events.add("completeResponse");
                done.complete(completeResponse);
            }

            @Override
            public void onError(Throwable error) {
                done.completeExceptionally(error);
            }
        });

        ChatResponse response = done.get(30, TimeUnit.SECONDS);

        // the final response is unchanged
        assertThat(response.aiMessage().text()).isEqualTo("Let me check.");
        assertThat(response.aiMessage().toolExecutionRequests()).hasSize(3);
        assertThat(response.aiMessage().toolExecutionRequests().get(0).name()).isEqualTo("getWeather");
        assertThat(response.aiMessage().toolExecutionRequests().get(0).arguments()).isEqualTo("{\"city\":\"Paris\"}");
        assertThat(response.aiMessage().toolExecutionRequests().get(1).name()).isEqualTo("getTime");
        assertThat(response.aiMessage().toolExecutionRequests().get(1).arguments())
                .isEqualTo("{\"zone\":\"Europe/Paris\"}");
        assertThat(response.aiMessage().toolExecutionRequests().get(2).name()).isEqualTo("getNews");

        // every function call is reported as complete, in order, with the same request the response carries;
        // the index keeps counting across frames
        assertThat(completeToolCalls).hasSize(3);
        for (int i = 0; i < 3; i++) {
            assertThat(completeToolCalls.get(i).index()).isEqualTo(i);
            assertThat(completeToolCalls.get(i).toolExecutionRequest())
                    .isEqualTo(response.aiMessage().toolExecutionRequests().get(i));
        }

        // Gemini function calls arrive complete, so nothing is reported as partial (as upstream)
        assertThat(partialToolCalls).isEmpty();

        // and all of it arrives before the complete response, nothing after it
        assertThat(events).containsExactly("partialResponse", "completeToolCall", "completeToolCall",
                "completeToolCall", "completeResponse");
    }

    @Test
    void textOnlyReplyFiresNoToolCallCallbacks() throws Exception {
        mock.raw().on("POST", STREAM_PATH)
                .replies(RawResponse.of(200, Map.of("Content-Type", "text/event-stream"),
                        """
                                data: {"candidates":[{"content":{"role":"model","parts":[{"text":"Hello"}]}}]}

                                data: {"candidates":[{"content":{"role":"model","parts":[{"text":"!"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":1,"candidatesTokenCount":2,"totalTokenCount":3}}

                                """));

        List<String> events = new CopyOnWriteArrayList<>();
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();

        streamingChatModel.chat("Hello", new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String partialResponse) {
                events.add("partialResponse");
            }

            @Override
            public void onPartialToolCall(PartialToolCall partialToolCall) {
                events.add("partialToolCall");
            }

            @Override
            public void onCompleteToolCall(CompleteToolCall completeToolCall) {
                events.add("completeToolCall");
            }

            @Override
            public void onCompleteResponse(ChatResponse completeResponse) {
                events.add("completeResponse");
                done.complete(completeResponse);
            }

            @Override
            public void onError(Throwable error) {
                done.completeExceptionally(error);
            }
        });

        ChatResponse response = done.get(30, TimeUnit.SECONDS);
        assertThat(response.aiMessage().text()).isEqualTo("Hello!");
        assertThat(response.aiMessage().hasToolExecutionRequests()).isFalse();
        assertThat(events).containsExactly("partialResponse", "partialResponse", "completeResponse");
    }

    @Singleton
    public static class DummyAuthProvider implements ModelAuthProvider {

        @Override
        public String getAuthorization(Input input) {
            return "Bearer somekey";
        }
    }
}
