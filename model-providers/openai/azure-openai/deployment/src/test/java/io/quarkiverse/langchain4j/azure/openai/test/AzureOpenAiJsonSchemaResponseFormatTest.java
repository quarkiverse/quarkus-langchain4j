package io.quarkiverse.langchain4j.azure.openai.test;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.mockapi.MockModelServer;
import io.quarkus.test.QuarkusExtensionTest;
import tools.jackson.databind.JsonNode;

/**
 * With {@code response-format=json_schema} the Azure OpenAI models have to behave like langchain4j's own OpenAI chat
 * model: advertise {@link Capability#RESPONSE_FORMAT_JSON_SCHEMA}, so that AI services send the JSON schema of the return
 * type with the request, and never send a {@code json_schema} response format without a schema.
 */
public class AzureOpenAiJsonSchemaResponseFormatTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class).addClasses(PersonExtractor.class, Person.class))
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideConfigKey("quarkus.langchain4j.azure-openai.chat-model.response-format", "json_schema")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.api-key", "whatever");

    public record Person(String name, int age) {
    }

    @RegisterAiService
    public interface PersonExtractor {

        Person extract(String text);
    }

    @Inject
    ChatModel chatModel;

    @Inject
    StreamingChatModel streamingChatModel;

    @Inject
    PersonExtractor personExtractor;

    @Inject
    MockModelServer mock;

    @BeforeEach
    void reset() {
        mock.reset();
    }

    @Test
    void modelsAdvertiseTheJsonSchemaCapability() {
        assertThat(chatModel.supportedCapabilities()).containsExactly(Capability.RESPONSE_FORMAT_JSON_SCHEMA);
        assertThat(streamingChatModel.supportedCapabilities()).containsExactly(Capability.RESPONSE_FORMAT_JSON_SCHEMA);
    }

    @Test
    @ActivateRequestContext
    void aiServiceSendsTheSchemaOfTheReturnTypeAsResponseFormat() {
        mock.chat().reply("{\"name\":\"Ada\",\"age\":36}");

        Person person = personExtractor.extract("Ada is 36 years old");
        assertThat(person).isEqualTo(new Person("Ada", 36));

        JsonNode requestBody = mock.chat().singleRequest().bodyAsJson();
        JsonNode responseFormat = requestBody.get("response_format");
        assertThat(responseFormat).withFailMessage("no response_format in %s", requestBody).isNotNull();
        assertThat(responseFormat.get("type").asText()).isEqualTo("json_schema");
        JsonNode schema = responseFormat.path("json_schema").path("schema");
        assertThat(schema.isMissingNode()).withFailMessage("no json_schema.schema in %s", requestBody).isFalse();
        assertThat(schema.get("type").asText()).isEqualTo("object");
        assertThat(schema.get("properties").get("name").get("type").asText()).isEqualTo("string");
        assertThat(schema.get("properties").get("age").get("type").asText()).isEqualTo("integer");

        // the schema goes with the request, so it is not described in the prompt any more
        assertThat(mock.chat().singleRequest().asChat().messages()).singleElement()
                .satisfies(message -> assertThat(message.text()).isEqualTo("Ada is 36 years old"));
    }

    @Test
    void requestWithoutResponseFormatSendsNoSchemaLessJsonSchemaFormat() {
        mock.chat().reply("ok");

        assertThat(chatModel.chat("hello")).isEqualTo("ok");

        JsonNode requestBody = mock.chat().singleRequest().bodyAsJson();
        assertThat(requestBody.has("response_format"))
                .withFailMessage("unexpected response_format in %s", requestBody).isFalse();
    }
}
