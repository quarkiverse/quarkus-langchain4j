package io.quarkiverse.langchain4j.test;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.function.Supplier;

import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

public class LargePromptTemplateTest {

    // more than 65535 characters
    private static final String SYSTEM_PROMPT = numberedWords("word", 70_000);
    // less than 65535 characters, but more than 65535 bytes, as the euro sign takes 3 bytes
    private static final String USER_PROMPT = numberedWords("€".repeat(100), 40_000);

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(new Supplier<JavaArchive>() {
                @Override
                public JavaArchive get() {
                    return ShrinkWrap.create(JavaArchive.class)
                            .addClasses(Assistant.class, EchoModelSupplier.class, EchoModel.class)
                            .addAsResource(new StringAsset(SYSTEM_PROMPT), "prompts/system.txt")
                            .addAsResource(new StringAsset(USER_PROMPT), "prompts/user.txt");
                }
            });

    @Inject
    Assistant assistant;

    @Test
    @ActivateRequestContext
    void systemMessage() {
        assertThat(assistant.largeSystemMessage("Hello")).isEqualTo(SYSTEM_PROMPT);
    }

    @Test
    @ActivateRequestContext
    void userMessage() {
        assertThat(assistant.largeUserMessage()).isEqualTo(USER_PROMPT);
    }

    private static String numberedWords(String word, int minLength) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; text.length() < minLength; i++) {
            text.append(word).append(i).append(' ');
        }
        return text.toString();
    }

    @RegisterAiService(chatLanguageModelSupplier = EchoModelSupplier.class, chatMemoryProviderSupplier = RegisterAiService.NoChatMemoryProviderSupplier.class)
    public interface Assistant {

        @SystemMessage(fromResource = "prompts/system.txt")
        String largeSystemMessage(@UserMessage String userMessage);

        @UserMessage(fromResource = "prompts/user.txt")
        String largeUserMessage();
    }

    @Singleton
    public static class EchoModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new EchoModel();
        }
    }

    /**
     * Answers with the text of the first message, which is the system message if there is one.
     */
    public static class EchoModel implements ChatModel {
        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            ChatMessage message = chatRequest.messages().get(0);
            String text = message instanceof dev.langchain4j.data.message.SystemMessage systemMessage
                    ? systemMessage.text()
                    : ((dev.langchain4j.data.message.UserMessage) message).singleText();
            return ChatResponse.builder().aiMessage(new AiMessage(text)).build();
        }
    }
}
