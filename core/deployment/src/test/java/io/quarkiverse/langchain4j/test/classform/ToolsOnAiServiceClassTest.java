package io.quarkiverse.langchain4j.test.classform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.ToolBox;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * The tools declared on a class-based AI service: the class is a tool box of its own AI service methods, along with
 * the {@code tools} attribute or the {@code @ToolBox} of a method, and the tools run on the bean of the service.
 */
public class ToolsOnAiServiceClassTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Calculator.class, ToolCallingModelSupplier.class, MemorySupplier.class,
                            MyChat.class, ToolsAttributeChat.class, ToolBoxChat.class, BaseChat.class,
                            InheritedToolChat.class));

    @Singleton
    public static class Calculator {

        @Tool("Computes the length of a text")
        public int stringLength(String s) {
            return s.length();
        }
    }

    /**
     * Calls the tool named by the user message, then replies with the result of the tool and the names of the tools
     * the request offered.
     */
    public static class ToolCallingModelSupplier implements Supplier<ChatModel> {

        @Override
        public ChatModel get() {
            return new ChatModel() {
                @Override
                public ChatResponse doChat(ChatRequest request) {
                    List<ChatMessage> messages = request.messages();
                    ChatMessage last = messages.get(messages.size() - 1);
                    if (last instanceof ToolExecutionResultMessage result) {
                        List<String> toolNames = new ArrayList<>();
                        for (ToolSpecification toolSpecification : request.toolSpecifications()) {
                            toolNames.add(toolSpecification.name());
                        }
                        Collections.sort(toolNames);
                        return ChatResponse.builder()
                                .aiMessage(AiMessage.from("tool said " + result.text() + " " + toolNames)).build();
                    }
                    String toolName = ((dev.langchain4j.data.message.UserMessage) last).singleText();
                    String arguments = "stringLength".equals(toolName) ? "{\"s\":\"tooltest\"}" : "{\"x\":2,\"y\":3}";
                    ToolExecutionRequest toolRequest = ToolExecutionRequest.builder().id("1").name(toolName)
                            .arguments(arguments).build();
                    return ChatResponse.builder().aiMessage(new AiMessage("", List.of(toolRequest)))
                            .finishReason(FinishReason.TOOL_EXECUTION).build();
                }
            };
        }
    }

    public static class MemorySupplier implements Supplier<ChatMemoryProvider> {

        @Override
        public ChatMemoryProvider get() {
            return new ChatMemoryProvider() {
                @Override
                public ChatMemory get(Object memoryId) {
                    return MessageWindowChatMemory.withMaxMessages(10);
                }
            };
        }
    }

    @RegisterAiService(chatLanguageModelSupplier = ToolCallingModelSupplier.class, chatMemoryProviderSupplier = MemorySupplier.class)
    public static class MyChat {

        @Inject
        Calculator calculator;

        @SystemMessage("You are a calculator. You can do basic addition. Use tools to do the calculation.")
        public native String chat(@UserMessage String message);

        @Tool("add 2 numbers")
        public int add(int x, int y) {
            // an injected field: the tool runs on the bean of the service
            return x + y + calculator.stringLength("");
        }
    }

    @RegisterAiService(chatLanguageModelSupplier = ToolCallingModelSupplier.class, chatMemoryProviderSupplier = MemorySupplier.class, tools = Calculator.class)
    public static class ToolsAttributeChat {

        public native String chat(@UserMessage String message);

        @Tool("add 2 numbers")
        public int add(int x, int y) {
            return x + y;
        }
    }

    @RegisterAiService(chatLanguageModelSupplier = ToolCallingModelSupplier.class, chatMemoryProviderSupplier = MemorySupplier.class)
    public static class ToolBoxChat {

        @ToolBox(Calculator.class)
        public native String withToolBox(@UserMessage String message);

        public native String withoutToolBox(@UserMessage String message);

        @Tool("add 2 numbers")
        public int add(int x, int y) {
            return x + y;
        }
    }

    public static class BaseChat {

        @Tool("add 2 numbers")
        public int add(int x, int y) {
            return x + y;
        }
    }

    @ApplicationScoped
    @RegisterAiService(chatLanguageModelSupplier = ToolCallingModelSupplier.class, chatMemoryProviderSupplier = MemorySupplier.class)
    public static class InheritedToolChat extends BaseChat {

        public native String chat(@UserMessage String message);
    }

    @Inject
    MyChat myChat;

    @Inject
    ToolsAttributeChat toolsAttributeChat;

    @Inject
    ToolBoxChat toolBoxChat;

    @Inject
    InheritedToolChat inheritedToolChat;

    @Test
    @ActivateRequestContext
    void theToolsOfTheClassAreUsed() {
        assertThat(myChat.chat("add")).isEqualTo("tool said 5 [add]");
    }

    @Test
    @ActivateRequestContext
    void theToolsOfTheClassAreAddedToTheToolsAttribute() {
        assertThat(toolsAttributeChat.chat("add")).isEqualTo("tool said 5 [add, stringLength]");
        assertThat(toolsAttributeChat.chat("stringLength")).isEqualTo("tool said 8 [add, stringLength]");
    }

    @Test
    @ActivateRequestContext
    void theToolsOfTheClassAreAddedToTheToolBoxOfAMethod() {
        assertThat(toolBoxChat.withToolBox("stringLength")).isEqualTo("tool said 8 [add, stringLength]");
        assertThat(toolBoxChat.withoutToolBox("add")).isEqualTo("tool said 5 [add]");
    }

    @Test
    @ActivateRequestContext
    void theToolsOfASuperclassAreUsed() {
        assertThat(inheritedToolChat.chat("add")).isEqualTo("tool said 5 [add]");
    }
}
