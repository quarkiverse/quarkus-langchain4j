package io.quarkiverse.langchain4j.test;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.data.image.Image;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.guardrail.InputGuardrail;
import dev.langchain4j.guardrail.InputGuardrailRequest;
import dev.langchain4j.guardrail.InputGuardrailResult;
import dev.langchain4j.guardrail.OutputGuardrail;
import dev.langchain4j.guardrail.OutputGuardrailRequest;
import dev.langchain4j.guardrail.OutputGuardrailResult;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserName;
import dev.langchain4j.service.V;
import dev.langchain4j.service.guardrail.InputGuardrails;
import dev.langchain4j.service.guardrail.OutputGuardrails;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

public class UserMessageProviderTest {

    @RegisterExtension
    static QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(RecordingChatModelSupplier.class, RecordingInputGuardrail.class,
                            RecordingOutputGuardrail.class));

    @Inject
    RecordingInputGuardrail inputGuardrail;

    @Inject
    RecordingOutputGuardrail outputGuardrail;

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
    public interface Teacher {

        String explain(@V("topic") String topic);
    }

    @RegisterAiService(chatLanguageModelSupplier = RecordingChatModelSupplier.class)
    public interface GuardedTeacher {

        @InputGuardrails(RecordingInputGuardrail.class)
        @OutputGuardrails(RecordingOutputGuardrail.class)
        String explain(@V("topic") String topic);
    }

    @RegisterAiService(chatLanguageModelSupplier = RecordingChatModelSupplier.class)
    public interface ConversationalTeacher {

        String explain(@MemoryId String conversation, String topic);
    }

    @RegisterAiService(chatLanguageModelSupplier = RecordingChatModelSupplier.class)
    public interface ImageDescriber {

        String describe(@V("subject") String subject, Image image);
    }

    @RegisterAiService(chatLanguageModelSupplier = RecordingChatModelSupplier.class)
    public interface Echo {

        String echo(String it);
    }

    @RegisterAiService(chatLanguageModelSupplier = RecordingChatModelSupplier.class)
    public interface NamedGreeter {

        String greet(@UserName String user);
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

    @Test
    @ActivateRequestContext
    public void resolvesVParameterInConfiguredUserMessage() {
        RecordingChatModel model = new RecordingChatModel();
        Teacher teacher = AiServices.builder(Teacher.class)
                .chatModel(model)
                .userMessage("Explain {{topic}}")
                .build();

        teacher.explain("graphs");

        assertThat(model.lastUserMessage).isEqualTo("Explain graphs");
    }

    @Test
    @ActivateRequestContext
    public void guardrailsReceiveConfiguredUserMessageTemplateAndVariables() {
        RecordingChatModel model = new RecordingChatModel();
        GuardedTeacher teacher = AiServices.builder(GuardedTeacher.class)
                .chatModel(model)
                .userMessage("Explain {{topic}}")
                .build();

        teacher.explain("graphs");

        // "it" names the only parameter, as for the templates of @UserMessage
        Map<String, Object> variables = Map.of("topic", "graphs", "it", "graphs");
        InputGuardrailRequest inputRequest = inputGuardrail.request();
        assertThat(inputRequest.userMessage().singleText()).isEqualTo("Explain graphs");
        assertThat(inputRequest.requestParams().userMessageTemplate()).isEqualTo("Explain {{topic}}");
        assertThat(inputRequest.requestParams().variables()).containsExactlyInAnyOrderEntriesOf(variables);
        OutputGuardrailRequest outputRequest = outputGuardrail.request();
        assertThat(outputRequest.requestParams().userMessageTemplate()).isEqualTo("Explain {{topic}}");
        assertThat(outputRequest.requestParams().variables()).containsExactlyInAnyOrderEntriesOf(variables);
    }

    @Test
    @ActivateRequestContext
    public void usesVParameterAsUserMessageWithoutConfiguredUserMessage() {
        RecordingChatModel model = new RecordingChatModel();
        Teacher teacher = AiServices.builder(Teacher.class)
                .chatModel(model)
                .build();

        teacher.explain("graphs");

        assertThat(model.lastUserMessage).isEqualTo("graphs");
    }

    @Test
    @ActivateRequestContext
    public void keepsUserNameWithConfiguredUserMessage() {
        RecordingChatModel model = new RecordingChatModel();
        NamedGreeter greeter = AiServices.builder(NamedGreeter.class)
                .chatModel(model)
                .userMessage("Hello")
                .build();

        greeter.greet("Alice");

        assertThat(model.lastUserMessage).isEqualTo("Hello");
        assertThat(model.lastUserName).isEqualTo("Alice");
    }

    @Test
    @ActivateRequestContext
    public void resolvesUnannotatedParameterInConfiguredUserMessage() {
        RecordingChatModel model = new RecordingChatModel();
        ConversationalTeacher teacher = AiServices.builder(ConversationalTeacher.class)
                .chatModel(model)
                .userMessage("Explain {{topic}}")
                .build();

        teacher.explain("conversation-1", "graphs");

        assertThat(model.lastUserMessage).isEqualTo("Explain graphs");
    }

    @Test
    @ActivateRequestContext
    public void keepsImageWithConfiguredUserMessage() {
        RecordingChatModel model = new RecordingChatModel();
        ImageDescriber describer = AiServices.builder(ImageDescriber.class)
                .chatModel(model)
                .userMessage("Describe the {{subject}}")
                .build();
        Image image = Image.builder().url("https://example.com/cat.png").build();

        describer.describe("cat", image);

        assertThat(model.lastContents).containsExactly(TextContent.from("Describe the cat"), ImageContent.from(image));
    }

    @Test
    @ActivateRequestContext
    public void usesTheOnlyUnannotatedArgumentAsUserMessage() {
        RecordingChatModel model = new RecordingChatModel();
        Echo echo = AiServices.builder(Echo.class)
                .chatModel(model)
                .userMessage("Ignored")
                .build();

        echo.echo("hi");

        assertThat(model.lastUserMessage).isEqualTo("hi");
    }

    @RequestScoped
    public static class RecordingInputGuardrail implements InputGuardrail {

        private InputGuardrailRequest request;

        @Override
        public InputGuardrailResult validate(InputGuardrailRequest request) {
            this.request = request;
            return success();
        }

        public InputGuardrailRequest request() {
            return request;
        }
    }

    @RequestScoped
    public static class RecordingOutputGuardrail implements OutputGuardrail {

        private OutputGuardrailRequest request;

        @Override
        public OutputGuardrailResult validate(OutputGuardrailRequest request) {
            this.request = request;
            return success();
        }

        public OutputGuardrailRequest request() {
            return request;
        }
    }

    public static class RecordingChatModelSupplier implements Supplier<ChatModel> {

        @Override
        public ChatModel get() {
            return new RecordingChatModel();
        }
    }

    public static class RecordingChatModel implements ChatModel {

        volatile String lastUserMessage;
        volatile String lastUserName;
        volatile List<Content> lastContents;

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            UserMessage userMessage = (UserMessage) chatRequest.messages().get(chatRequest.messages().size() - 1);
            lastContents = userMessage.contents();
            lastUserMessage = ((TextContent) lastContents.get(0)).text();
            lastUserName = userMessage.name();
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from("{\"text\": \"ha\"}"))
                    .build();
        }
    }
}
