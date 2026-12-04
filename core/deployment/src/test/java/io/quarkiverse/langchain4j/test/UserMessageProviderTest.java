package io.quarkiverse.langchain4j.test;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import jakarta.enterprise.context.control.ActivateRequestContext;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.V;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

public class UserMessageProviderTest {

    @RegisterExtension
    static QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(RecordingChatModelSupplier.class));

    public record Joke(String text) {
    }

    @RegisterAiService(chatLanguageModelSupplier = RecordingChatModelSupplier.class)
    public interface JokeTeller {

        String tellJoke();

        Joke joke();
    }

    @RegisterAiService(chatLanguageModelSupplier = RecordingChatModelSupplier.class)
    public interface Greeter {

        String greet(@MemoryId String name);
    }

    @RegisterAiService(chatLanguageModelSupplier = RecordingChatModelSupplier.class)
    public interface RolePlayer {

        @SystemMessage("You are a {{role}}")
        String play(@V("role") String role);
    }

    @Test
    @ActivateRequestContext
    public void usesConfiguredUserMessage() {
        RecordingChatModel model = new RecordingChatModel();
        JokeTeller jokeTeller = AiServices.builder(JokeTeller.class)
                .chatModel(model)
                .userMessage("Tell me a joke")
                .build();

        jokeTeller.tellJoke();

        assertThat(model.lastUserMessage).isEqualTo("Tell me a joke");
    }

    @Test
    @ActivateRequestContext
    public void appendsOutputFormatInstructionsToConfiguredUserMessage() {
        RecordingChatModel model = new RecordingChatModel();
        JokeTeller jokeTeller = AiServices.builder(JokeTeller.class)
                .chatModel(model)
                .userMessage("Tell me a joke")
                .build();

        assertThat(jokeTeller.joke().text()).isEqualTo("ha");
        assertThat(model.lastUserMessage).startsWith("Tell me a joke").contains("You must answer strictly");
    }

    @Test
    @ActivateRequestContext
    public void userMessageProviderReceivesMemoryIdAndMessageIsStoredInMemory() {
        RecordingChatModel model = new RecordingChatModel();
        Map<Object, ChatMemory> memories = new ConcurrentHashMap<>();
        Greeter greeter = AiServices.builder(Greeter.class)
                .chatModel(model)
                .chatMemoryProvider(memoryId -> memories.computeIfAbsent(memoryId,
                        id -> MessageWindowChatMemory.withMaxMessages(10)))
                .userMessageProvider(memoryId -> "Say hello to " + memoryId)
                .build();

        greeter.greet("Klaus");

        assertThat(model.lastUserMessage).isEqualTo("Say hello to Klaus");
        List<ChatMessage> stored = memories.get("Klaus").messages();
        assertThat(((UserMessage) stored.get(0)).singleText()).isEqualTo("Say hello to Klaus");
    }

    @Test
    @ActivateRequestContext
    public void resolvesVariablesOfTheSystemMessageInConfiguredUserMessage() {
        RecordingChatModel model = new RecordingChatModel();
        RolePlayer rolePlayer = AiServices.builder(RolePlayer.class)
                .chatModel(model)
                .userMessage("Greet me as a {{role}}")
                .build();

        rolePlayer.play("pirate");

        assertThat(model.lastUserMessage).isEqualTo("Greet me as a pirate");
    }

    public static class RecordingChatModelSupplier implements Supplier<ChatModel> {

        @Override
        public ChatModel get() {
            return new RecordingChatModel();
        }
    }

    public static class RecordingChatModel implements ChatModel {

        volatile String lastUserMessage;

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            UserMessage userMessage = (UserMessage) chatRequest.messages().get(chatRequest.messages().size() - 1);
            lastUserMessage = userMessage.singleText();
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from("{\"text\": \"ha\"}"))
                    .build();
        }
    }
}
