package io.quarkiverse.langchain4j.skills.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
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
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.ToolProvider;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.skills.Skills;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Multi;

/**
 * A {@code SkillsConfigurator} may hand out skills that carry their own tools. These tools must be offered to the model
 * only after it activated the skill, for AI services that use {@code @Skills}.
 */
public class SkillScopedToolsTest {

    private static final Path SKILLS_DIR = Path.of("src/test/resources/skills").toAbsolutePath();

    private static final List<Set<String>> TOOLS_PER_REQUEST = new CopyOnWriteArrayList<>();

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(
                            ScopedToolsConfigurator.class,
                            ScopedTools.class,
                            SkillsService.class,
                            AllSkillsService.class,
                            StreamingSkillsService.class,
                            ActivatingStreamingChatModelSupplier.class,
                            ActivatingStreamingChatModel.class,
                            ToolProviderService.class,
                            ScopedToolProviderSupplier.class,
                            ActivatingChatModelSupplier.class,
                            ActivatingChatModel.class))
            .overrideRuntimeConfigKey("quarkus.langchain4j.skills.directories", SKILLS_DIR.toString());

    public static class ScopedTools {

        @Tool("Tool that belongs to the foobar skill")
        public String scopedTool() {
            return "scoped result";
        }
    }

    public static class ActivatingChatModel implements ChatModel {

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            return respond(chatRequest);
        }

        static ChatResponse respond(ChatRequest chatRequest) {
            Set<String> toolNames = new TreeSet<>();
            for (ToolSpecification specification : chatRequest.toolSpecifications()) {
                toolNames.add(specification.name());
            }
            TOOLS_PER_REQUEST.add(toolNames);

            boolean activated = false;
            for (ChatMessage message : chatRequest.messages()) {
                if (message instanceof ToolExecutionResultMessage) {
                    activated = true;
                }
            }
            if (activated) {
                return ChatResponse.builder().aiMessage(new AiMessage("done")).build();
            }
            ToolExecutionRequest activate = ToolExecutionRequest.builder()
                    .id("1")
                    .name("activate_skill")
                    .arguments("{\"skill_name\":\"foobar-skill\"}")
                    .build();
            return ChatResponse.builder().aiMessage(AiMessage.from(activate)).build();
        }
    }

    public static class ActivatingStreamingChatModel implements StreamingChatModel {

        @Override
        public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
            ChatResponse response = ActivatingChatModel.respond(chatRequest);
            if (response.aiMessage().text() != null) {
                handler.onPartialResponse(response.aiMessage().text());
            }
            handler.onCompleteResponse(response);
        }
    }

    @Singleton
    public static class ActivatingStreamingChatModelSupplier implements Supplier<StreamingChatModel> {

        @Override
        public StreamingChatModel get() {
            return new ActivatingStreamingChatModel();
        }
    }

    @Singleton
    public static class ActivatingChatModelSupplier implements Supplier<ChatModel> {

        @Override
        public ChatModel get() {
            return new ActivatingChatModel();
        }
    }

    @RegisterAiService(chatLanguageModelSupplier = ActivatingChatModelSupplier.class, chatMemoryProviderSupplier = RegisterAiService.NoChatMemoryProviderSupplier.class)
    @Skills("foobar-skill")
    public interface SkillsService {
        String chat(@UserMessage String msg);
    }

    @RegisterAiService(chatLanguageModelSupplier = ActivatingChatModelSupplier.class, chatMemoryProviderSupplier = RegisterAiService.NoChatMemoryProviderSupplier.class)
    @Skills
    public interface AllSkillsService {
        String chat(@UserMessage String msg);
    }

    @RegisterAiService(streamingChatLanguageModelSupplier = ActivatingStreamingChatModelSupplier.class, chatMemoryProviderSupplier = RegisterAiService.NoChatMemoryProviderSupplier.class)
    @Skills("foobar-skill")
    public interface StreamingSkillsService {
        Multi<String> chat(@UserMessage String msg);
    }

    @Singleton
    public static class ScopedToolProviderSupplier implements Supplier<ToolProvider> {

        @Inject
        ScopedToolsConfigurator configurator;

        @Override
        public ToolProvider get() {
            return configurator.createToolProvider(List.of());
        }
    }

    @RegisterAiService(chatLanguageModelSupplier = ActivatingChatModelSupplier.class, toolProviderSupplier = ScopedToolProviderSupplier.class, chatMemoryProviderSupplier = RegisterAiService.NoChatMemoryProviderSupplier.class)
    public interface ToolProviderService {
        String chat(@UserMessage String msg);
    }

    @Inject
    SkillsService skillsService;

    @Inject
    ToolProviderService toolProviderService;

    @Inject
    AllSkillsService allSkillsService;

    @Inject
    StreamingSkillsService streamingSkillsService;

    @BeforeEach
    void reset() {
        TOOLS_PER_REQUEST.clear();
    }

    @Test
    @ActivateRequestContext
    void scopedToolsAreOfferedOnlyAfterTheSkillIsActivatedWithSkillsAnnotation() {
        skillsService.chat("hello");

        assertScopedToolsAppearAfterActivation();
    }

    @Test
    @ActivateRequestContext
    void scopedToolsAreOfferedOnlyAfterTheSkillIsActivatedWithToolProvider() {
        toolProviderService.chat("hello");

        assertScopedToolsAppearAfterActivation();
    }

    @Test
    @ActivateRequestContext
    void scopedToolsAreOfferedOnlyAfterTheSkillIsActivatedWithAllSkills() {
        allSkillsService.chat("hello");

        assertScopedToolsAppearAfterActivation();
    }

    @Test
    @ActivateRequestContext
    void scopedToolsAreOfferedOnlyAfterTheSkillIsActivatedWhenStreaming() {
        streamingSkillsService.chat("hello").collect().asList().await().indefinitely();

        assertScopedToolsAppearAfterActivation();
    }

    private static void assertScopedToolsAppearAfterActivation() {
        assertThat(TOOLS_PER_REQUEST).hasSize(2);
        assertThat(TOOLS_PER_REQUEST.get(0)).contains("activate_skill").doesNotContain("scopedTool");
        assertThat(TOOLS_PER_REQUEST.get(1)).contains("activate_skill", "scopedTool");
    }
}
