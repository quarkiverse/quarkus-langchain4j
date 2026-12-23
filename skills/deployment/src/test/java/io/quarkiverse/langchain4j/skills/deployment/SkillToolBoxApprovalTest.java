package io.quarkiverse.langchain4j.skills.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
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
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.skills.SkillToolBox;
import io.quarkiverse.langchain4j.skills.Skills;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A tool of a skill that requires approval must not run before it is approved.
 */
public class SkillToolBoxApprovalTest {

    private static final Path SKILLS_DIR = Path.of("src/test/resources/skills").toAbsolutePath();

    private static final AtomicInteger TOOL_CALLS = new AtomicInteger();

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(new Supplier<JavaArchive>() {
                @Override
                public JavaArchive get() {
                    return ShrinkWrap.create(JavaArchive.class).addClasses(ApprovedTools.class, Assistant.class,
                            CallingChatModelSupplier.class, CallingChatModel.class);
                }
            })
            .overrideRuntimeConfigKey("quarkus.langchain4j.skills.directories", SKILLS_DIR.toString());

    @ApplicationScoped
    public static class ApprovedTools {

        @Tool(requiresApproval = true)
        public String approvedTool() {
            TOOL_CALLS.incrementAndGet();
            return "approved result";
        }
    }

    public static class CallingChatModel implements ChatModel {

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            int toolResults = 0;
            for (ChatMessage message : chatRequest.messages()) {
                if (message instanceof ToolExecutionResultMessage) {
                    toolResults++;
                }
            }
            if (toolResults == 0) {
                return call("activate_skill", "{\"skill_name\":\"foobar-skill\"}");
            }
            if (toolResults == 1) {
                return call("approvedTool", "{}");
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
    public static class CallingChatModelSupplier implements Supplier<ChatModel> {

        @Override
        public ChatModel get() {
            return new CallingChatModel();
        }
    }

    @RegisterAiService(chatLanguageModelSupplier = CallingChatModelSupplier.class)
    @ApplicationScoped
    public interface Assistant {

        @Skills("foobar-skill")
        @SkillToolBox(skill = "foobar-skill", tools = ApprovedTools.class)
        Result<String> chat(@MemoryId String memoryId, @UserMessage String message);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @Inject
    Assistant assistant;

    @Test
    void toolOfTheSkillRunsOnlyAfterItIsApproved() {
        Result<String> suspended = assistant.chat("1", "hello");

        assertThat(TOOL_CALLS).hasValue(0);
        assertThat(suspended.toolApprovalRequest()).isNotNull();
        assertThat(suspended.toolApprovalRequest().pendingToolCalls()).hasSize(1);

        Result<String> resumed = assistant.resume("1", suspended.toolApprovalRequest().approveAll());

        assertThat(resumed.content()).isEqualTo("done");
        assertThat(TOOL_CALLS).hasValue(1);
    }
}
