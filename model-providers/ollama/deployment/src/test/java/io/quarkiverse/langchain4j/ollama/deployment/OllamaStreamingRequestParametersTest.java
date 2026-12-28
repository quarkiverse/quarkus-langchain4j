package io.quarkiverse.langchain4j.ollama.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import io.quarkiverse.langchain4j.mockapi.CapturedRequest;
import io.quarkiverse.langchain4j.mockapi.ChatReply;
import io.quarkiverse.langchain4j.mockapi.MockModelServer;
import io.quarkus.test.QuarkusExtensionTest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The per-request {@code ChatRequestParameters} (response format, sampling parameters, model name) must reach the Ollama
 * request of the streaming model the same way they do for the blocking upstream model.
 */
public class OllamaStreamingRequestParametersTest {

    @RegisterExtension
    static final QuarkusExtensionTest test = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideConfigKey("quarkus.langchain4j.chat-model.provider", "ollama")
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
    void jsonSchemaResponseFormatIsSentAsFormat() throws Exception {
        mock.chat().reply(ChatReply.text("{\"firstname\":\"Alan\"}"));

        ChatRequest request = ChatRequest.builder()
                .messages(UserMessage.from("Tell me about Alan Wake"))
                .responseFormat(ResponseFormat.builder()
                        .type(ResponseFormatType.JSON)
                        .jsonSchema(JsonSchema.builder()
                                .name("Person")
                                .rootElement(JsonObjectSchema.builder()
                                        .description("A person")
                                        .addStringProperty("firstname", "The firstname")
                                        .required("firstname")
                                        .build())
                                .build())
                        .build())
                .build();

        ChatResponse response = chat(request);
        assertThat(response.aiMessage().text()).isEqualTo("{\"firstname\":\"Alan\"}");

        JsonNode body = singleRequestBody();
        assertThat(body.get("stream").asBoolean()).isTrue();
        assertThat(body.get("format")).isEqualTo(new ObjectMapper().readTree("""
                {
                    "type": "object",
                    "description": "A person",
                    "properties": {
                        "firstname": {
                            "description": "The firstname",
                            "type": "string"
                        }
                    },
                    "required": [ "firstname" ]
                }
                """));
    }

    @Test
    void plainJsonResponseFormatIsSentAsJson() throws Exception {
        mock.chat().reply(ChatReply.text("{}"));

        ChatRequest request = ChatRequest.builder()
                .messages(UserMessage.from("Give me JSON"))
                .responseFormat(ResponseFormat.JSON)
                .build();

        chat(request);

        JsonNode body = singleRequestBody();
        assertThat(body.get("format").asString()).isEqualTo("json");
    }

    @Test
    void requestParametersOverrideTheConfiguredModelOptions() throws Exception {
        mock.chat().reply(ChatReply.text("Hello!"));

        ChatRequest request = ChatRequest.builder()
                .messages(UserMessage.from("Say hello"))
                .modelName("other-model")
                .temperature(0.1)
                .topK(5)
                .topP(0.5)
                .maxOutputTokens(42)
                .stopSequences(List.of("END"))
                .build();

        chat(request);

        JsonNode body = singleRequestBody();
        assertThat(body.get("model").asString()).isEqualTo("other-model");
        assertThat(body.get("options")).isEqualTo(new ObjectMapper().readTree("""
                {
                    "temperature": 0.1,
                    "top_k": 5,
                    "top_p": 0.5,
                    "num_predict": 42,
                    "stop": [ "END" ]
                }
                """));
    }

    @Test
    void requestWithoutParametersKeepsTheConfiguredModelOptions() throws Exception {
        mock.chat().reply(ChatReply.text("Hello!"));

        chat(ChatRequest.builder().messages(UserMessage.from("Say hello")).build());

        JsonNode body = singleRequestBody();
        assertThat(body.get("model").asString()).isEqualTo("llama3.2");
        assertThat(body.has("format")).isFalse();
        assertThat(body.get("options")).isEqualTo(new ObjectMapper().readTree("""
                {
                    "temperature": 0.8,
                    "top_k": 40,
                    "top_p": 0.9
                }
                """));
    }

    private JsonNode singleRequestBody() {
        CapturedRequest r = mock.chat().singleRequest();
        assertThat(r.path()).isEqualTo("/ollama/api/chat");
        return r.bodyAsJson();
    }

    private ChatResponse chat(ChatRequest request) throws Exception {
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();
        List<String> partials = new CopyOnWriteArrayList<>();
        streamingChatModel.chat(request, new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String partialResponse) {
                partials.add(partialResponse);
            }

            @Override
            public void onCompleteResponse(ChatResponse completeResponse) {
                done.complete(completeResponse);
            }

            @Override
            public void onError(Throwable error) {
                done.completeExceptionally(error);
            }
        });
        return done.get(10, TimeUnit.SECONDS);
    }
}
