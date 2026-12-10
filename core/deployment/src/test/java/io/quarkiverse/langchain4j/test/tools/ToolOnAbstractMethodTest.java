package io.quarkiverse.langchain4j.test.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.service.MemoryId;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.ToolBox;
import io.quarkiverse.langchain4j.runtime.aiservice.NoopChatMemory;
import io.quarkiverse.langchain4j.test.Lists;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Tests that {@code @Tool} declared on an abstract method (of an interface or of an abstract class)
 * is discovered on the concrete bean that implements it, like LangChain4j does
 * ({@code ToolService#findTools} looks the annotation up on the supertypes of the tool object).
 */
public class ToolOnAbstractMethodTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(
                            ToolInterface.class,
                            ToolInterfaceImpl.class,
                            AbstractTool.class,
                            AbstractToolImpl.class,
                            AiServiceWithInterfaceTool.class,
                            AiServiceWithAbstractClassTool.class,
                            MyChatModelSupplier.class,
                            MyChatModel.class,
                            MyMemoryProviderSupplier.class,
                            Lists.class));

    @Inject
    AiServiceWithInterfaceTool aiServiceWithInterfaceTool;

    @Inject
    AiServiceWithAbstractClassTool aiServiceWithAbstractClassTool;

    @Test
    @ActivateRequestContext
    void toolDeclaredOnAbstractInterfaceMethod() {
        String uuid = UUID.randomUUID().toString();
        var r = aiServiceWithInterfaceTool.chat("abc", "interfaceTool - " + uuid);
        assertThat(r).contains("impl:" + uuid);
    }

    @Test
    @ActivateRequestContext
    void toolDeclaredOnAbstractClassMethods() {
        String uuid = UUID.randomUUID().toString();
        var r = aiServiceWithAbstractClassTool.chat("abc", "abstractTool - " + uuid);
        assertThat(r).contains("impl:" + uuid);

        uuid = UUID.randomUUID().toString();
        r = aiServiceWithAbstractClassTool.chat("abc", "concreteTool - " + uuid);
        assertThat(r).contains("abstract:" + uuid);
    }

    // --- Tool interfaces and classes ---

    public interface ToolInterface {
        @Tool("interface tool")
        String interfaceTool(String m);
    }

    @Singleton
    public static class ToolInterfaceImpl implements ToolInterface {
        @Override
        public String interfaceTool(String m) {
            return "impl:" + m;
        }
    }

    public abstract static class AbstractTool {
        @Tool("abstract tool")
        public abstract String abstractTool(String m);

        @Tool("concrete tool of an abstract class")
        public String concreteTool(String m) {
            return "abstract:" + m;
        }
    }

    @Singleton
    public static class AbstractToolImpl extends AbstractTool {
        @Override
        public String abstractTool(String m) {
            return "impl:" + m;
        }
    }

    // --- AI Services ---

    @RegisterAiService(chatLanguageModelSupplier = MyChatModelSupplier.class, chatMemoryProviderSupplier = MyMemoryProviderSupplier.class)
    public interface AiServiceWithInterfaceTool {
        @ToolBox(ToolInterfaceImpl.class)
        String chat(@MemoryId String memoryId, @dev.langchain4j.service.UserMessage String msg);
    }

    @RegisterAiService(chatLanguageModelSupplier = MyChatModelSupplier.class, chatMemoryProviderSupplier = MyMemoryProviderSupplier.class)
    public interface AiServiceWithAbstractClassTool {
        @ToolBox(AbstractToolImpl.class)
        String chat(@MemoryId String memoryId, @dev.langchain4j.service.UserMessage String msg);
    }

    // --- Mock ChatModel ---

    public static class MyChatModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new MyChatModel();
        }
    }

    public static class MyChatModel implements ChatModel {
        @Override
        public ChatResponse chat(List<ChatMessage> messages) {
            throw new UnsupportedOperationException("Should not be called");
        }

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            List<ChatMessage> messages = chatRequest.messages();
            if (messages.size() == 1) {
                String text = ((UserMessage) messages.get(0)).singleText();
                var segments = text.split(" - ");
                var toolName = segments[0];
                var content = segments[1];
                return ChatResponse.builder()
                        .aiMessage(new AiMessage("cannot be blank",
                                List.of(ToolExecutionRequest.builder()
                                        .id("tool-" + toolName)
                                        .name(toolName)
                                        .arguments("{\"m\":\"" + content + "\"}")
                                        .build())))
                        .tokenUsage(new TokenUsage(0, 0))
                        .finishReason(FinishReason.TOOL_EXECUTION)
                        .build();
            } else if (messages.size() == 3) {
                ToolExecutionResultMessage last = (ToolExecutionResultMessage) Lists.last(messages);
                return ChatResponse.builder()
                        .aiMessage(AiMessage.from("response: " + last.text()))
                        .build();
            }
            return ChatResponse.builder().aiMessage(new AiMessage("Unexpected")).build();
        }
    }

    public static class MyMemoryProviderSupplier implements Supplier<ChatMemoryProvider> {
        @Override
        public ChatMemoryProvider get() {
            return memoryId -> new NoopChatMemory();
        }
    }
}
