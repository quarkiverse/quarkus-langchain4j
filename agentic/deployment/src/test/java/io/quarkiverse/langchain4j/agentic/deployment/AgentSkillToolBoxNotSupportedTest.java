package io.quarkiverse.langchain4j.agentic.deployment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.util.function.Consumer;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.ChatModelSupplier;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import io.quarkiverse.langchain4j.skills.SkillToolBox;
import io.quarkiverse.langchain4j.skills.Skills;
import io.quarkus.test.QuarkusExtensionTest;

public class AgentSkillToolBoxNotSupportedTest {

    private static final String FOOBAR_SKILL = """
            ---
            name: foobar-skill
            description: A foobar skill for testing purposes
            ---

            This is the foobar skill content.
            """;

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(new Supplier<JavaArchive>() {
                @Override
                public JavaArchive get() {
                    return ShrinkWrap.create(JavaArchive.class)
                            .addClasses(NoOpChatModel.class, AgentWithSkillToolBox.class, SkillTools.class)
                            .addAsResource(new StringAsset(FOOBAR_SKILL), "skills/foobar-skill/SKILL.md");
                }
            })
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.api-key", "whatever")
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideRuntimeConfigKey("quarkus.langchain4j.skills.directories", "classpath:skills")
            .assertException(new Consumer<Throwable>() {
                @Override
                public void accept(Throwable e) {
                    assertThat(e).hasStackTraceContaining("@SkillToolBox is only supported on the methods of an AI service");
                }
            });

    @ApplicationScoped
    public static class SkillTools {

        @Tool
        public String skillTool() {
            return "result";
        }
    }

    public static class NoOpChatModel implements ChatModel {
        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            return ChatResponse.builder().aiMessage(new AiMessage("")).build();
        }
    }

    public interface AgentWithSkillToolBox {

        @UserMessage("{{request}}")
        @Agent(description = "Agent with the tools of a skill", outputKey = "answer")
        @Skills("foobar-skill")
        @SkillToolBox(skill = "foobar-skill", tools = SkillTools.class)
        String assist(@V("request") String request);

        @ChatModelSupplier
        static ChatModel chatModel() {
            return new NoOpChatModel();
        }
    }

    @Inject
    AgentWithSkillToolBox agentWithSkillToolBox;

    @Test
    void shouldNotReachHere() {
        fail("The application should have failed to build");
    }
}
