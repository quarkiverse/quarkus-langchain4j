package io.quarkiverse.langchain4j.test;

import static dev.langchain4j.data.message.SystemMessage.findAll;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.function.Supplier;

import jakarta.enterprise.context.control.ActivateRequestContext;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.CreatedAware;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

public class SystemMessageTransformerTest {

    @RegisterExtension
    static QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(EchoSystemMessageChatModelSupplier.class));

    @CreatedAware
    @RegisterAiService(chatLanguageModelSupplier = EchoSystemMessageChatModelSupplier.class)
    public interface AssistantWithSystemMessage {

        @SystemMessage("You are a helpful assistant.")
        String chat(@UserMessage String userMessage);
    }

    @CreatedAware
    @RegisterAiService(chatLanguageModelSupplier = EchoSystemMessageChatModelSupplier.class)
    public interface Assistant {

        String chat(@UserMessage String userMessage);
    }

    @Test
    @ActivateRequestContext
    void transformsAnnotatedSystemMessage() {
        AssistantWithSystemMessage assistant = AiServices.builder(AssistantWithSystemMessage.class)
                .chatModel(new EchoSystemMessageChatModel())
                .systemMessageTransformer(systemMessage -> systemMessage + " Answer in French.")
                .build();

        assertThat(assistant.chat("hello")).isEqualTo("You are a helpful assistant. Answer in French.");
    }

    @Test
    @ActivateRequestContext
    void transformerReceivesInvocationContext() {
        Assistant assistant = AiServices.builder(Assistant.class)
                .chatModel(new EchoSystemMessageChatModel())
                .systemMessageTransformer((systemMessage, invocationContext) -> systemMessage == null
                        ? "Invoked by " + invocationContext.methodName()
                        : systemMessage)
                .build();

        assertThat(assistant.chat("hello")).isEqualTo("Invoked by chat");
    }

    @Test
    @ActivateRequestContext
    void transformerCanRemoveSystemMessage() {
        AssistantWithSystemMessage assistant = AiServices.builder(AssistantWithSystemMessage.class)
                .chatModel(new EchoSystemMessageChatModel())
                .systemMessageTransformer(systemMessage -> null)
                .build();

        assertThat(assistant.chat("hello")).isEqualTo("none");
    }

    public static class EchoSystemMessageChatModelSupplier implements Supplier<ChatModel> {

        @Override
        public ChatModel get() {
            return new EchoSystemMessageChatModel();
        }
    }

    public static class EchoSystemMessageChatModel implements ChatModel {

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            List<String> systemMessages = findAll(chatRequest.messages()).stream()
                    .map(m -> m.text())
                    .toList();
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from(systemMessages.isEmpty() ? "none" : String.join("|", systemMessages)))
                    .build();
        }
    }
}
