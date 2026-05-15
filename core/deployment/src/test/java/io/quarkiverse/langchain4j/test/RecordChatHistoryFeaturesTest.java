package io.quarkiverse.langchain4j.test;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.data.image.Image;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.guardrail.OutputGuardrail;
import dev.langchain4j.guardrail.OutputGuardrailResult;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import dev.langchain4j.service.guardrail.OutputGuardrails;
import io.quarkiverse.langchain4j.RecordChatHistory;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.SharedMemory;
import io.quarkiverse.langchain4j.test.streaming.StreamTestUtils;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Recording next to the AI service features added after the recording was first proposed: the class form,
 * {@code @SharedMemory}, post-guardrail output and content arguments without {@code @UserMessage}.
 */
public class RecordChatHistoryFeaturesTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(ClassFormAssistant.class, InterfaceAssistant.class, Rewriter.class,
                            EchoModelSupplier.class, RecordingChatHistoryStore.class, StreamTestUtils.class));

    @Inject
    ClassFormAssistant classForm;

    @Inject
    InterfaceAssistant assistant;

    @Inject
    RecordingChatHistoryStore recorder;

    @BeforeEach
    void cleanup() {
        recorder.clear();
    }

    @Test
    @ActivateRequestContext
    void classFormServiceIsRecorded() {
        assertThat(classForm.say("hi")).isEqualTo("Say hi");

        assertThat(recorder.entries()).extracting(RecordingChatHistoryStore.Entry::type)
                .containsExactly("user", "agent", "completed");
        assertThat(recorder.entries("agent").get(0).message()).isEqualTo("Say hi");
    }

    @Test
    @ActivateRequestContext
    void sharedMemoryIdIsTheRecordedMemoryId() {
        assertThat(assistant.shared("hello")).isEqualTo("hello");

        assertThat(recorder.entries("user").get(0).memoryId()).asString().endsWith("#" + SharedMemory.DEFAULT);
    }

    @Test
    @ActivateRequestContext
    void agentMessageIsTheOneRewrittenByTheOutputGuardrail() {
        assertThat(assistant.guarded("hello")).isEqualTo("rewritten");

        assertThat(recorder.entries("agent").get(0).message()).isEqualTo("rewritten");
    }

    @Test
    @ActivateRequestContext
    void contentArgumentWithoutUserMessageIsRecorded() {
        assertThat(assistant.describe(ImageContent.from(Image.builder().url("https://example.com/cat.png").build())))
                .isNotNull();

        assertThat(recorder.entries("user")).singleElement()
                .satisfies(entry -> assertThat(entry.message()).contains("ImageContent"));
    }

    @RecordChatHistory
    @RegisterAiService(chatLanguageModelSupplier = EchoModelSupplier.class)
    public static class ClassFormAssistant {

        @UserMessage("Say {{text}}")
        public native String say(@V("text") String text);
    }

    @RecordChatHistory
    @RegisterAiService(chatLanguageModelSupplier = EchoModelSupplier.class, chatMemoryProviderSupplier = StreamTestUtils.FakeMemoryProviderSupplier.class)
    public interface InterfaceAssistant {

        @SharedMemory
        String shared(@UserMessage String message);

        @OutputGuardrails(Rewriter.class)
        String guarded(@UserMessage String message);

        String describe(ImageContent image);
    }

    @ApplicationScoped
    public static class Rewriter implements OutputGuardrail {
        @Override
        public OutputGuardrailResult validate(AiMessage responseFromLLM) {
            return successWith("rewritten");
        }
    }

    public static class EchoModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new ChatModel() {
                @Override
                public ChatResponse doChat(ChatRequest request) {
                    var last = (dev.langchain4j.data.message.UserMessage) request.messages()
                            .get(request.messages().size() - 1);
                    String text = last.hasSingleText() ? last.singleText() : "described";
                    return ChatResponse.builder().aiMessage(AiMessage.from(text)).build();
                }
            };
        }
    }
}
