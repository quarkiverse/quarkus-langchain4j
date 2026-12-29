package io.quarkiverse.langchain4j.test;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.UserMessage;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * The beans the extension provides must give way to the beans of the application.
 */
public class ApplicationBeansReplaceReserveBeansTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Greeter.class, ApplicationGreeter.class,
                            ApplicationChatMemoryProvider.class, UnusedChatModel.class));

    @Inject
    Greeter greeter;

    @Inject
    ChatMemoryProvider chatMemoryProvider;

    @Test
    void applicationBeanReplacesTheGeneratedAiService() {
        assertThat(greeter.greet("Ada")).isEqualTo("from the application");
    }

    @Test
    void applicationBeanReplacesTheSyntheticChatMemoryProvider() {
        assertThat(chatMemoryProvider).isInstanceOf(ApplicationChatMemoryProvider.class);
    }

    interface Greeter {
        @UserMessage("Hello {name}")
        String greet(String name);
    }

    @Singleton
    public static class ApplicationGreeter implements Greeter {
        @Override
        public String greet(String name) {
            return "from the application";
        }
    }

    @Singleton
    public static class ApplicationChatMemoryProvider implements ChatMemoryProvider {
        @Override
        public ChatMemory get(Object memoryId) {
            return MessageWindowChatMemory.withMaxMessages(5);
        }
    }

    @Singleton
    public static class UnusedChatModel implements ChatModel {
    }
}
