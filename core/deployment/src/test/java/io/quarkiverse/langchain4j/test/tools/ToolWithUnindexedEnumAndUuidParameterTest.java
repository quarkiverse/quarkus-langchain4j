package io.quarkiverse.langchain4j.test.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.DayOfWeek;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.json.JsonEnumSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonSchemaElement;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A {@code @Tool} parameter (or a field of a complex parameter) typed as an enum that is <em>not</em> in the Jandex
 * index (a JDK enum such as {@link DayOfWeek} or {@link TimeUnit}, or one from a dependency without an index) is
 * still described to the LLM as an enum schema, and a {@link UUID} as a string, the same way plain langchain4j does it
 * ({@code JsonSchemaElementUtils} uses {@code Class#isEnum()} and treats {@code UUID} as a JSON string).
 * quarkus-langchain4j builds the schema itself and used to look both up through the index only, so they fell through
 * to the complex-type branch and were sent as an empty object schema: the model is told to supply an object where
 * the tool expects one of a fixed set of names, or a UUID string.
 */
public class ToolWithUnindexedEnumAndUuidParameterTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(MyAiService.class, MyTools.class, Reminder.class, Priority.class,
                            MyChatModelSupplier.class, MyChatModel.class));

    @Inject
    MyAiService aiService;

    @Test
    @ActivateRequestContext
    void jdkEnumParametersAreDescribedAsEnums() {
        String schema = aiService.chat("schema:schedule");

        assertThat(schema).isEqualTo(
                "day:enum[MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY, SATURDAY, SUNDAY](Day of the week)"
                        + ",unit:enum[NANOSECONDS, MICROSECONDS, MILLISECONDS, SECONDS, MINUTES, HOURS, DAYS]"
                        + ",priority:enum[LOW, HIGH]"
                        + "|required=[day, unit, priority]");
    }

    @Test
    @ActivateRequestContext
    void uuidParameterIsDescribedAsString() {
        String schema = aiService.chat("schema:lookup");

        assertThat(schema).isEqualTo("id:string(String in a UUID format),ref:string(Reference)|required=[id, ref]");
    }

    @Test
    @ActivateRequestContext
    void jdkEnumAndUuidFieldsOfComplexParameterAreDescribed() {
        String schema = aiService.chat("schema:remind");

        // Jandex reports fields sorted by name
        assertThat(schema).isEqualTo("reminder:{"
                + "day:enum[MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY, SATURDAY, SUNDAY]"
                + ",id:string(String in a UUID format)"
                + ",text:string"
                + "|required=[day, id, text]}|required=[reminder]");
    }

    @Test
    @ActivateRequestContext
    void jdkEnumAndUuidArgumentsReachTheTool() {
        String result = aiService.chat("execute:remind");

        assertThat(result).isEqualTo("day=FRIDAY;id=123e4567-e89b-12d3-a456-426614174000;text=standup");
    }

    @RegisterAiService(chatLanguageModelSupplier = MyChatModelSupplier.class, tools = MyTools.class)
    public interface MyAiService {
        String chat(@UserMessage String instruction);
    }

    public enum Priority {
        LOW,
        HIGH
    }

    public static class Reminder {
        public String text;
        public DayOfWeek day;
        public UUID id;
    }

    @ApplicationScoped
    public static class MyTools {

        @Tool("Schedule something")
        public String schedule(@P("Day of the week") DayOfWeek day, TimeUnit unit, Priority priority) {
            return day + "/" + unit + "/" + priority;
        }

        @Tool("Look something up")
        public String lookup(UUID id, @P("Reference") UUID ref) {
            return id + "/" + ref;
        }

        @Tool("Set a reminder")
        public String remind(Reminder reminder) {
            return "day=" + reminder.day + ";id=" + reminder.id + ";text=" + reminder.text;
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
                                .arguments("{\"reminder\":{\"day\":\"FRIDAY\",\"id\":\"123e4567-e89b-12d3-a456-426614174000\","
                                        + "\"text\":\"standup\"}}")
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
         * Renders the parameter schema of one tool as
         * {@code name:string(description),name:enum[A, B],name:{nested}|required=[...]} so the assertions can run
         * outside the QuarkusExtensionTest classloader.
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
            if (element instanceof JsonEnumSchema enumSchema) {
                return ":enum" + enumSchema.enumValues() + describe(enumSchema.description());
            }
            if (element instanceof JsonStringSchema stringSchema) {
                return ":string" + describe(stringSchema.description());
            }
            return ":" + element.getClass().getSimpleName();
        }

        private static String describe(String description) {
            return description == null ? "" : "(" + description + ")";
        }
    }
}
