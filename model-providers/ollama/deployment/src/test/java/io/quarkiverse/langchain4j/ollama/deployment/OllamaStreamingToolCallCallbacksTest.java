package io.quarkiverse.langchain4j.ollama.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteToolCall;
import dev.langchain4j.model.chat.response.PartialToolCall;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import io.quarkiverse.langchain4j.mockapi.ChatReply;
import io.quarkiverse.langchain4j.mockapi.MockModelServer;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * The Quarkus Ollama streaming model must report every streamed tool call through the typed
 * {@link StreamingChatResponseHandler#onCompleteToolCall(CompleteToolCall)} callback, as langchain4j's own Ollama
 * client does, and not only on the final {@link ChatResponse}. Ollama never streams tool-call arguments token by
 * token (every {@code tool_calls} element carries a complete JSON object), so there is no partial tool call to
 * report — again as upstream.
 */
public class OllamaStreamingToolCallCallbacksTest {

    @RegisterExtension
    static final QuarkusExtensionTest test = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideConfigKey("quarkus.langchain4j.devservices.enabled", "false");

    @Inject
    StreamingChatModel streamingChatModel;

    @Inject
    MockModelServer mock;

    @BeforeEach
    void reset() {
        mock.reset();
    }

    @Test
    void reportsEachStreamedToolCallBeforeTheCompleteResponse() throws Exception {
        mock.chat().reply(ChatReply.toolCall("getWeather", Map.of("city", "Paris"))
                .addToolCall("getTime", Map.of("zone", "Europe/Paris")));

        List<String> events = new CopyOnWriteArrayList<>();
        List<PartialToolCall> partialToolCalls = new CopyOnWriteArrayList<>();
        List<CompleteToolCall> completeToolCalls = new CopyOnWriteArrayList<>();
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();

        streamingChatModel.chat(ChatRequest.builder().messages(UserMessage.from("weather and time?"))
                .toolSpecifications(
                        ToolSpecification.builder().name("getWeather")
                                .parameters(JsonObjectSchema.builder().addStringProperty("city").build()).build(),
                        ToolSpecification.builder().name("getTime")
                                .parameters(JsonObjectSchema.builder().addStringProperty("zone").build()).build())
                .build(), new StreamingChatResponseHandler() {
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

        ChatResponse response = done.get(10, TimeUnit.SECONDS);

        // the final response is unchanged
        assertThat(response.aiMessage().toolExecutionRequests()).hasSize(2);
        assertThat(response.aiMessage().toolExecutionRequests().get(0).name()).isEqualTo("getWeather");
        assertThat(response.aiMessage().toolExecutionRequests().get(0).arguments()).isEqualTo("{\"city\":\"Paris\"}");
        assertThat(response.aiMessage().toolExecutionRequests().get(1).name()).isEqualTo("getTime");
        assertThat(response.aiMessage().toolExecutionRequests().get(1).arguments())
                .isEqualTo("{\"zone\":\"Europe/Paris\"}");

        // every tool call is reported as complete, in order, with the same request the response carries
        assertThat(completeToolCalls).hasSize(2);
        assertThat(completeToolCalls.get(0).index()).isEqualTo(0);
        assertThat(completeToolCalls.get(0).toolExecutionRequest())
                .isEqualTo(response.aiMessage().toolExecutionRequests().get(0));
        assertThat(completeToolCalls.get(1).index()).isEqualTo(1);
        assertThat(completeToolCalls.get(1).toolExecutionRequest())
                .isEqualTo(response.aiMessage().toolExecutionRequests().get(1));

        // Ollama tool calls arrive complete, so nothing is reported as partial (as upstream)
        assertThat(partialToolCalls).isEmpty();

        // and all of it arrives before the complete response, nothing after it
        assertThat(events).last().isEqualTo("completeResponse");
        assertThat(events).containsExactly("completeToolCall", "completeToolCall", "completeResponse");
    }

    @Test
    void textOnlyReplyFiresNoToolCallCallbacks() throws Exception {
        mock.chat().reply(ChatReply.text("Hello!").chunks(List.of("Hello", "!")));

        List<String> events = new CopyOnWriteArrayList<>();
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();

        streamingChatModel.chat(ChatRequest.builder().messages(UserMessage.from("Hello")).build(),
                new StreamingChatResponseHandler() {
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

        ChatResponse response = done.get(10, TimeUnit.SECONDS);
        assertThat(response.aiMessage().text()).isEqualTo("Hello!");
        assertThat(response.aiMessage().hasToolExecutionRequests()).isFalse();
        assertThat(events).containsExactly("partialResponse", "partialResponse", "completeResponse");
    }
}
