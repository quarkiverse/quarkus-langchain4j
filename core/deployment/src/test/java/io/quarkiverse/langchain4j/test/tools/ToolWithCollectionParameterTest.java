package io.quarkiverse.langchain4j.test.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.SortedSet;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.json.JsonArraySchema;
import dev.langchain4j.model.chat.request.json.JsonIntegerSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonSchemaElement;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A {@code @Tool} parameter (or a field of a complex parameter) typed as any {@link Collection} is described to the
 * LLM as a JSON array, the same way plain langchain4j does it ({@code JsonSchemaElementUtils} checks
 * {@code Collection.class.isAssignableFrom(clazz)}). quarkus-langchain4j builds the schema itself and used to
 * recognise only {@code List} and {@code Set} by exact name, so {@code Collection<String>}, {@code ArrayList<Integer>}
 * or {@code SortedSet<String>} fell through to the complex-type branch and were sent as an empty object schema: the
 * model is told to supply an object where the tool expects an array.
 */
public class ToolWithCollectionParameterTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(MyAiService.class, MyTools.class, Ticket.class,
                            MyChatModelSupplier.class, MyChatModel.class));

    @Inject
    MyAiService aiService;

    @Test
    @ActivateRequestContext
    void collectionParametersAreDescribedAsArrays() {
        String schema = aiService.chat("schema:tag");

        assertThat(schema).isEqualTo("tags:[string],scores:[integer],names:[string]|required=[tags, scores, names]");
    }

    @Test
    @ActivateRequestContext
    void collectionFieldOfComplexParameterIsDescribedAsArray() {
        String schema = aiService.chat("schema:file");

        // Jandex reports fields sorted by name
        assertThat(schema).isEqualTo("ticket:{labels:[string],title|required=[labels, title]}|required=[ticket]");
    }

    @Test
    @ActivateRequestContext
    void collectionArgumentsReachTheTool() {
        String result = aiService.chat("execute:tag");

        assertThat(result).isEqualTo("tags=a+b;scores=1+2;names=x+y");
    }

    @RegisterAiService(chatLanguageModelSupplier = MyChatModelSupplier.class, tools = MyTools.class)
    public interface MyAiService {
        String chat(@UserMessage String instruction);
    }

    public static class Ticket {
        public String title;
        public Collection<String> labels;
    }

    @ApplicationScoped
    public static class MyTools {

        @Tool("Tag something")
        public String tag(Collection<String> tags, ArrayList<Integer> scores, SortedSet<String> names) {
            return "tags=" + String.join("+", tags)
                    + ";scores=" + scores.stream().map(String::valueOf).collect(Collectors.joining("+"))
                    + ";names=" + String.join("+", names);
        }

        @Tool("File a ticket")
        public String file(Ticket ticket) {
            return "filed";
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
            if (chatRequest.messages().size() == 3) {
                // the tool has been executed, hand its result back as the answer
                ToolExecutionResultMessage result = (ToolExecutionResultMessage) chatRequest.messages().get(2);
                return ChatResponse.builder()
                        .aiMessage(AiMessage.from(result.text()))
                        .finishReason(FinishReason.STOP)
                        .build();
            }
            String instruction = ((dev.langchain4j.data.message.UserMessage) chatRequest.messages().get(0)).singleText();
            String toolName = instruction.substring(instruction.indexOf(':') + 1);
            if (instruction.startsWith("execute:")) {
                return ChatResponse.builder()
                        .aiMessage(AiMessage.from(ToolExecutionRequest.builder()
                                .id("1")
                                .name(toolName)
                                .arguments("{\"tags\":[\"a\",\"b\"],\"scores\":[1,2],\"names\":[\"y\",\"x\"]}")
                                .build()))
                        .finishReason(FinishReason.TOOL_EXECUTION)
                        .build();
            }
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from(render(chatRequest.toolSpecifications(), toolName)))
                    .finishReason(FinishReason.STOP)
                    .build();
        }

        /**
         * Renders the parameter schema of one tool as {@code name,name:[items],name:{nested}|required=[...]} so the
         * assertions can run outside the QuarkusExtensionTest classloader.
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
                    .map(e -> e.getKey() + render(e.getValue()))
                    .collect(Collectors.joining(",")) + "|required=" + schema.required();
        }

        private static String render(JsonSchemaElement element) {
            if (element instanceof JsonObjectSchema nested) {
                return ":{" + renderProperties(nested) + "}";
            }
            if (element instanceof JsonArraySchema array) {
                return ":[" + renderItems(array.items()) + "]";
            }
            return "";
        }

        private static String renderItems(JsonSchemaElement items) {
            if (items instanceof JsonStringSchema) {
                return "string";
            }
            if (items instanceof JsonIntegerSchema) {
                return "integer";
            }
            if (items instanceof JsonObjectSchema nested) {
                return "{" + renderProperties(nested) + "}";
            }
            return items.getClass().getSimpleName();
        }
    }
}
