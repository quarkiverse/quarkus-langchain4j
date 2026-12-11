package io.quarkiverse.langchain4j.test.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonSchemaElement;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A complex (object) {@code @Tool} parameter is described to the LLM as a JSON object schema. Plain langchain4j
 * ({@code ToolSpecifications} via {@code JsonSchemaElementUtils}) lists every field of that object as
 * {@code required} unless the field carries {@code @JsonProperty(required = false)}, so a model that honours the
 * schema always supplies them. quarkus-langchain4j builds this schema itself at build time and has to mirror that:
 * without the {@code required} list every nested field is optional, the model may leave any of them out, and the
 * tool receives {@code null} where the user's type never expected one.
 */
public class ToolWithNestedObjectParameterTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(MyAiService.class, MyTools.class, Address.class, PostalAddress.class, Person.class,
                            MyChatModelSupplier.class, MyChatModel.class));

    @Inject
    MyAiService aiService;

    /**
     * Fields of a nested object are required by default; a {@code @JsonProperty} on a field decides for that
     * field (and upstream treats a {@code @JsonProperty} without {@code required = true} as not required).
     */
    @Test
    @ActivateRequestContext
    void nestedObjectFieldsAreRequiredUnlessJsonPropertySaysOtherwise() {
        String schema = aiService.chat("deliver");

        // Jandex reports fields sorted by name
        assertThat(schema).isEqualTo("address:{city,note,street,zip|required=[city, street]}|required=[address]");
    }

    /**
     * Fields inherited from a superclass are part of the schema already; they must be required too, and so must
     * the fields of an object nested inside another object.
     */
    @Test
    @ActivateRequestContext
    void inheritedAndDeeplyNestedFieldsAreRequired() {
        String schema = aiService.chat("register");

        assertThat(schema).isEqualTo(
                "person:{home:{city,note,street,zip,country|required=[city, street, country]},name|required=[home, name]}"
                        + "|required=[person]");
    }

    @RegisterAiService(chatLanguageModelSupplier = MyChatModelSupplier.class, tools = MyTools.class)
    public interface MyAiService {
        String chat(@UserMessage String toolName);
    }

    public static class Address {
        public String street;
        public String city;
        @JsonProperty(required = false)
        public String zip;
        @JsonProperty("note")
        public String note;
        @JsonIgnore
        public String internalId;
        public static String IGNORED_STATIC = "static";
    }

    public static class PostalAddress extends Address {
        public String country;
    }

    public static class Person {
        public String name;
        public PostalAddress home;
    }

    @ApplicationScoped
    public static class MyTools {

        @Tool("Deliver to an address")
        public String deliver(Address address) {
            return "delivered";
        }

        @Tool("Register a person")
        public String register(Person person) {
            return "registered";
        }
    }

    public static class MyChatModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new MyChatModel();
        }
    }

    public static class MyChatModel implements ChatModel {

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            String toolName = ((dev.langchain4j.data.message.UserMessage) chatRequest.messages().get(0)).singleText();
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from(render(chatRequest.toolSpecifications(), toolName)))
                    .finishReason(FinishReason.STOP)
                    .build();
        }

        /**
         * Renders the parameter schema of one tool as {@code name,name:{nested}|required=[...]} so the assertions
         * can run outside the QuarkusExtensionTest classloader.
         */
        private static String render(List<ToolSpecification> toolSpecifications, String toolName) {
            ToolSpecification spec = toolSpecifications.stream()
                    .filter(s -> toolName.equals(s.name()))
                    .findFirst()
                    .orElseThrow(() -> new RuntimeException("No tool named " + toolName));
            return renderProperties(spec.parameters());
        }

        private static String renderProperties(JsonObjectSchema schema) {
            return schema.properties().entrySet().stream()
                    .map(MyChatModel::render)
                    .collect(Collectors.joining(",")) + "|required=" + schema.required();
        }

        private static String render(Map.Entry<String, JsonSchemaElement> property) {
            if (property.getValue() instanceof JsonObjectSchema nested) {
                return property.getKey() + ":{" + renderProperties(nested) + "}";
            }
            return property.getKey();
        }
    }
}
