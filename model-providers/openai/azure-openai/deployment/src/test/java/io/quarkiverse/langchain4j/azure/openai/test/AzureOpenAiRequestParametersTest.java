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

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.request.ToolChoice;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import io.quarkiverse.langchain4j.mockapi.MockModelServer;
import io.quarkus.test.QuarkusExtensionTest;
import tools.jackson.databind.JsonNode;

/**
 * The response format, tool choice and parallel-tool-calls settings carried by a {@link ChatRequest} have to reach the
 * Azure OpenAI request body, the way they do for langchain4j's own OpenAI models.
 */
public class AzureOpenAiRequestParametersTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.api-key", "whatever");

    private static final ResponseFormat JSON_SCHEMA_FORMAT = ResponseFormat.builder()
            .type(dev.langchain4j.model.chat.request.ResponseFormatType.JSON)
            .jsonSchema(JsonSchema.builder()
                    .name("Person")
                    .rootElement(JsonObjectSchema.builder()
                            .addStringProperty("name")
                            .addIntegerProperty("age")
                            .required("name", "age")
                            .build())
                    .build())
            .build();

    private static final ToolSpecification WEATHER_TOOL = ToolSpecification.builder()
            .name("getWeather")
            .description("Returns the weather")
            .parameters(JsonObjectSchema.builder().addStringProperty("city").required("city").build())
            .build();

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
    void jsonSchemaResponseFormatOfTheRequestIsSent() {
        chatModel.chat(ChatRequest.builder()
                .messages(UserMessage.from("hello"))
                .parameters(ChatRequestParameters.builder().responseFormat(JSON_SCHEMA_FORMAT).build())
                .build());

        assertJsonSchemaResponseFormat(mock.chat().singleRequest().bodyAsJson());
    }

    @Test
    void jsonResponseFormatOfTheRequestIsSentAsJsonObject() {
        chatModel.chat(ChatRequest.builder()
                .messages(UserMessage.from("hello"))
                .parameters(ChatRequestParameters.builder().responseFormat(ResponseFormat.JSON).build())
                .build());

        JsonNode requestBody = mock.chat().singleRequest().bodyAsJson();
        assertThat(requestBody.get("response_format").get("type").asText()).isEqualTo("json_object");
        assertThat(requestBody.get("response_format").has("json_schema")).isFalse();
    }

    @Test
    void toolChoiceAndParallelToolCallsOfTheRequestAreSent() {
        chatModel.chat(ChatRequest.builder()
                .messages(UserMessage.from("hello"))
                .parameters(OpenAiChatRequestParameters.builder()
                        .toolSpecifications(WEATHER_TOOL)
                        .toolChoice(ToolChoice.REQUIRED)
                        .parallelToolCalls(false)
                        .build())
                .build());

        assertToolChoiceAndParallelToolCalls(mock.chat().singleRequest().bodyAsJson());
    }

    @Test
    void streamingModelSendsResponseFormatToolChoiceAndParallelToolCalls() throws Exception {
        ChatResponse response = stream(ChatRequest.builder()
                .messages(UserMessage.from("hello"))
                .parameters(OpenAiChatRequestParameters.builder()
                        .responseFormat(JSON_SCHEMA_FORMAT)
                        .toolSpecifications(WEATHER_TOOL)
                        .toolChoice(ToolChoice.REQUIRED)
                        .parallelToolCalls(false)
                        .build())
                .build());
        assertThat(response.aiMessage().text()).isEqualTo("ok");

        JsonNode requestBody = mock.chat().singleRequest().bodyAsJson();
        assertThat(requestBody.get("stream").asBoolean()).isTrue();
        assertJsonSchemaResponseFormat(requestBody);
        assertToolChoiceAndParallelToolCalls(requestBody);
    }

    @Test
    void requestWithoutTheseParametersSendsNoneOfThem() throws Exception {
        chatModel.chat(ChatRequest.builder()
                .messages(UserMessage.from("hello"))
                .parameters(ChatRequestParameters.builder().toolSpecifications(WEATHER_TOOL).build())
                .build());
        stream(ChatRequest.builder()
                .messages(UserMessage.from("hello"))
                .parameters(ChatRequestParameters.builder().toolSpecifications(WEATHER_TOOL).build())
                .build());

        assertThat(mock.chat().requests()).hasSize(2);
        for (var request : mock.chat().requests()) {
            JsonNode requestBody = request.bodyAsJson();
            assertThat(requestBody.has("response_format")).isFalse();
            assertThat(requestBody.has("tool_choice")).isFalse();
            assertThat(requestBody.has("parallel_tool_calls")).isFalse();
            assertThat(requestBody.get("tools")).hasSize(1);
        }
    }

    private ChatResponse stream(ChatRequest request) throws Exception {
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

    private static void assertJsonSchemaResponseFormat(JsonNode requestBody) {
        JsonNode responseFormat = requestBody.get("response_format");
        assertThat(responseFormat).withFailMessage("no response_format in %s", requestBody).isNotNull();
        assertThat(responseFormat.get("type").asText()).isEqualTo("json_schema");
        JsonNode jsonSchema = responseFormat.get("json_schema");
        assertThat(jsonSchema.get("name").asText()).isEqualTo("Person");
        assertThat(jsonSchema.get("strict").asBoolean()).isFalse();
        JsonNode schema = jsonSchema.get("schema");
        assertThat(schema.get("type").asText()).isEqualTo("object");
        assertThat(schema.get("properties").get("name").get("type").asText()).isEqualTo("string");
        assertThat(schema.get("properties").get("age").get("type").asText()).isEqualTo("integer");
        assertThat(schema.get("required").toString()).isEqualTo("[\"name\",\"age\"]");
    }

    private static void assertToolChoiceAndParallelToolCalls(JsonNode requestBody) {
        assertThat(requestBody.get("tools")).hasSize(1);
        assertThat(requestBody.get("tool_choice").asText()).isEqualTo("required");
        assertThat(requestBody.get("parallel_tool_calls").asBoolean()).isFalse();
    }
}
