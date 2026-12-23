package io.quarkiverse.langchain4j.skills.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.skills.SkillToolBox;
import io.quarkiverse.langchain4j.skills.Skills;
import io.quarkus.test.QuarkusExtensionTest;

public class SkillToolBoxUnlistedSkillTest {

    private static final Path SKILLS_DIR = Path.of("src/test/resources/skills").toAbsolutePath();

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(new Supplier<JavaArchive>() {
                @Override
                public JavaArchive get() {
                    return ShrinkWrap.create(JavaArchive.class).addClasses(ScopedTools.class,
                            ServiceWithUnlistedSkill.class, NoOpChatModelSupplier.class, NoOpChatModel.class);
                }
            })
            .overrideRuntimeConfigKey("quarkus.langchain4j.skills.directories", SKILLS_DIR.toString())
            .assertException(new Consumer<Throwable>() {
                @Override
                public void accept(Throwable e) {
                    assertThat(e).hasStackTraceContaining("@SkillToolBox refers to skill 'bazqux-skill'");
                }
            });

    @ApplicationScoped
    public static class ScopedTools {

        @Tool
        public String scopedTool() {
            return "scoped result";
        }
    }

    public static class NoOpChatModel implements ChatModel {
        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            return ChatResponse.builder().aiMessage(new AiMessage("")).build();
        }
    }

    @Singleton
    public static class NoOpChatModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new NoOpChatModel();
        }
    }

    @RegisterAiService(chatLanguageModelSupplier = NoOpChatModelSupplier.class, chatMemoryProviderSupplier = RegisterAiService.NoChatMemoryProviderSupplier.class)
    public interface ServiceWithUnlistedSkill {

        @Skills("foobar-skill")
        @SkillToolBox(skill = "bazqux-skill", tools = ScopedTools.class)
        String chat(@UserMessage String msg);
    }

    @Test
    void shouldNotReachHere() {
        throw new AssertionError("The application should have failed to build");
    }
}
