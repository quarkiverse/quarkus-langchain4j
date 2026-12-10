package io.quarkiverse.langchain4j.test.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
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
 * Tests that a {@code @Tool} method of a parent class stays a tool when a subclass overrides it
 * without repeating the annotation, like LangChain4j does: {@code ToolService#findTools} looks the
 * annotation up on the overridden method of the supertypes ({@code Utils#getAnnotatedMethod}).
 */
public class ToolInheritanceOverrideWithoutAnnotationTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(
                            ParentTool.class,
                            ChildOverridingWithoutAnnotation.class,
                            ChildOverridingWithoutAnnotationAndOwnTool.class,
                            ToolInterface.class,
                            ImplOverridingDefaultWithoutAnnotation.class,
                            AiServiceWithChildTool.class,
                            AiServiceWithChildAndOwnTool.class,
                            AiServiceWithInterfaceImplTool.class,
                            MyChatModelSupplier.class,
                            MyChatModel.class,
                            MyMemoryProviderSupplier.class,
                            Lists.class));

    @Inject
    AiServiceWithChildTool aiServiceWithChildTool;

    @Inject
    AiServiceWithChildAndOwnTool aiServiceWithChildAndOwnTool;

    @Inject
    AiServiceWithInterfaceImplTool aiServiceWithInterfaceImplTool;

    @BeforeEach
    void reset() {
        MyChatModel.receivedToolNames.clear();
    }

    @Test
    @ActivateRequestContext
    void overriddenToolWithoutAnnotationIsStillATool() {
        String uuid = UUID.randomUUID().toString();
        var r = aiServiceWithChildTool.chat("abc", "parentTool - " + uuid);
        assertThat(MyChatModel.receivedToolNames).containsExactly("parentTool");
        assertThat(r).contains("child:" + uuid);
    }

    @Test
    @ActivateRequestContext
    void overriddenToolWithoutAnnotationIsStillAToolWhenTheChildDeclaresItsOwnTools() {
        String uuid = UUID.randomUUID().toString();
        var r = aiServiceWithChildAndOwnTool.chat("abc", "parentTool - " + uuid);
        assertThat(MyChatModel.receivedToolNames).containsExactlyInAnyOrder("parentTool", "ownTool");
        assertThat(r).contains("child:" + uuid);

        uuid = UUID.randomUUID().toString();
        r = aiServiceWithChildAndOwnTool.chat("abc", "ownTool - " + uuid);
        assertThat(r).contains("own:" + uuid);
    }

    @Test
    @ActivateRequestContext
    void overriddenInterfaceDefaultToolWithoutAnnotationIsStillATool() {
        String uuid = UUID.randomUUID().toString();
        var r = aiServiceWithInterfaceImplTool.chat("abc", "interfaceTool - " + uuid);
        assertThat(MyChatModel.receivedToolNames).containsExactlyInAnyOrder("interfaceTool", "implTool");
        assertThat(r).contains("impl:" + uuid);
    }

    // --- Tool classes ---

    public static class ParentTool {
        @Tool("parent tool")
        public String parentTool(String m) {
            return "parent:" + m;
        }
    }

    @Singleton
    public static class ChildOverridingWithoutAnnotation extends ParentTool {
        @Override
        public String parentTool(String m) {
            return "child:" + m;
        }
    }

    @Singleton
    public static class ChildOverridingWithoutAnnotationAndOwnTool extends ParentTool {
        @Override
        public String parentTool(String m) {
            return "child:" + m;
        }

        @Tool("own tool")
        public String ownTool(String m) {
            return "own:" + m;
        }
    }

    public interface ToolInterface {
        @Tool("interface tool")
        default String interfaceTool(String m) {
            return "iface:" + m;
        }
    }

    @Singleton
    public static class ImplOverridingDefaultWithoutAnnotation implements ToolInterface {
        @Override
        public String interfaceTool(String m) {
            return "impl:" + m;
        }

        @Tool("impl tool")
        public String implTool(String m) {
            return m;
        }
    }

    // --- AI Services ---

    @RegisterAiService(chatLanguageModelSupplier = MyChatModelSupplier.class, chatMemoryProviderSupplier = MyMemoryProviderSupplier.class)
    public interface AiServiceWithChildTool {
        @ToolBox(ChildOverridingWithoutAnnotation.class)
        String chat(@MemoryId String memoryId, @dev.langchain4j.service.UserMessage String msg);
    }

    @RegisterAiService(chatLanguageModelSupplier = MyChatModelSupplier.class, chatMemoryProviderSupplier = MyMemoryProviderSupplier.class)
    public interface AiServiceWithChildAndOwnTool {
        @ToolBox(ChildOverridingWithoutAnnotationAndOwnTool.class)
        String chat(@MemoryId String memoryId, @dev.langchain4j.service.UserMessage String msg);
    }

    @RegisterAiService(chatLanguageModelSupplier = MyChatModelSupplier.class, chatMemoryProviderSupplier = MyMemoryProviderSupplier.class)
    public interface AiServiceWithInterfaceImplTool {
        @ToolBox(ImplOverridingDefaultWithoutAnnotation.class)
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

        static final List<String> receivedToolNames = new CopyOnWriteArrayList<>();

        @Override
        public ChatResponse chat(List<ChatMessage> messages) {
            throw new UnsupportedOperationException("Should not be called");
        }

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            List<ChatMessage> messages = chatRequest.messages();
            if (messages.size() == 1) {
                receivedToolNames.clear();
                for (ToolSpecification toolSpecification : chatRequest.toolSpecifications()) {
                    receivedToolNames.add(toolSpecification.name());
                }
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
