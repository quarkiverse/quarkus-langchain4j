package io.quarkiverse.langchain4j.skills.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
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
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.skills.SkillToolBox;
import io.quarkiverse.langchain4j.skills.Skills;
import io.quarkus.test.QuarkusExtensionTest;

public class SkillToolBoxTest {

    private static final Path SKILLS_DIR = Path.of("src/test/resources/skills").toAbsolutePath();

    private static final List<Set<String>> TOOLS_PER_REQUEST = new CopyOnWriteArrayList<>();

    private static final AtomicInteger SCOPED_TOOL_CALLS = new AtomicInteger();

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(new Supplier<JavaArchive>() {
                @Override
                public JavaArchive get() {
                    return ShrinkWrap.create(JavaArchive.class).addClasses(ScopedTools.class, OtherScopedTools.class,
                            SkillToolBoxService.class, ActivatingChatModelSupplier.class, ActivatingChatModel.class);
                }
            })
            .overrideRuntimeConfigKey("quarkus.langchain4j.skills.directories", SKILLS_DIR.toString());

    @ApplicationScoped
    public static class ScopedTools {

        @Tool("Tool that belongs to the foobar skill")
        public String scopedTool() {
            SCOPED_TOOL_CALLS.incrementAndGet();
            return "scoped result";
        }
    }

    @ApplicationScoped
    public static class OtherScopedTools {

        @Tool("Tool that belongs to the bazqux skill")
        public String otherScopedTool() {
            return "other scoped result";
        }
    }

    public static class ActivatingChatModel implements ChatModel {

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            Set<String> toolNames = new TreeSet<>();
            for (ToolSpecification specification : chatRequest.toolSpecifications()) {
                toolNames.add(specification.name());
            }
            TOOLS_PER_REQUEST.add(toolNames);

            int toolResults = 0;
            boolean scopedToolCalled = false;
            for (ChatMessage message : chatRequest.messages()) {
                if (message instanceof ToolExecutionResultMessage toolResult) {
                    toolResults++;
                    scopedToolCalled |= "scopedTool".equals(toolResult.toolName());
                }
            }
            if (toolResults == 0) {
                return call("activate_skill", "{\"skill_name\":\"foobar-skill\"}");
            }
            if (toolNames.contains("scopedTool") && !scopedToolCalled) {
                return call("scopedTool", "{}");
            }
            return ChatResponse.builder().aiMessage(new AiMessage("done")).build();
        }

        private static ChatResponse call(String toolName, String arguments) {
            ToolExecutionRequest request = ToolExecutionRequest.builder()
                    .id(toolName)
                    .name(toolName)
                    .arguments(arguments)
                    .build();
            return ChatResponse.builder().aiMessage(AiMessage.from(request)).build();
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
    public interface SkillToolBoxService {

        @Skills("foobar-skill")
        @SkillToolBox(skill = "foobar-skill", tools = ScopedTools.class)
        String withScopedTools(@UserMessage String msg);

        @Skills
        @SkillToolBox(skill = "foobar-skill", tools = ScopedTools.class)
        @SkillToolBox(skill = "bazqux-skill", tools = OtherScopedTools.class)
        String withToolsForTwoSkills(@UserMessage String msg);

        @Skills("foobar-skill")
        String withoutScopedTools(@UserMessage String msg);
    }

    @Inject
    SkillToolBoxService service;

    @BeforeEach
    void reset() {
        TOOLS_PER_REQUEST.clear();
        SCOPED_TOOL_CALLS.set(0);
    }

    @Test
    @ActivateRequestContext
    void toolsOfTheSkillAreOfferedAndExecutedAfterTheSkillIsActivated() {
        assertThat(service.withScopedTools("hello")).isEqualTo("done");

        assertThat(TOOLS_PER_REQUEST).hasSize(3);
        assertThat(TOOLS_PER_REQUEST.get(0)).doesNotContain("scopedTool");
        assertThat(TOOLS_PER_REQUEST.get(1)).contains("activate_skill", "scopedTool");
        assertThat(SCOPED_TOOL_CALLS).hasValue(1);
    }

    @Test
    @ActivateRequestContext
    void onlyTheToolsOfTheActivatedSkillAreOffered() {
        assertThat(service.withToolsForTwoSkills("hello")).isEqualTo("done");

        assertThat(TOOLS_PER_REQUEST.get(1)).contains("scopedTool").doesNotContain("otherScopedTool");
        assertThat(SCOPED_TOOL_CALLS).hasValue(1);
    }

    @Test
    @ActivateRequestContext
    void methodWithoutSkillToolBoxDoesNotGetTheTools() {
        assertThat(service.withoutScopedTools("hello")).isEqualTo("done");

        assertThat(TOOLS_PER_REQUEST).hasSize(2);
        assertThat(TOOLS_PER_REQUEST.get(1)).doesNotContain("scopedTool");
        assertThat(SCOPED_TOOL_CALLS).hasValue(0);
    }
}
