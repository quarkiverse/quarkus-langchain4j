package io.quarkiverse.langchain4j.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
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
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.image.ImageModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RecordChatHistory;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

public class RecordChatHistoryOutcomeTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(OutcomeService.class, TextChatModelSupplier.class, FakeImageModel.class,
                            RecordingChatHistoryStore.class));

    @Inject
    OutcomeService service;

    @Inject
    RecordingChatHistoryStore recorder;

    @BeforeEach
    void cleanup() {
        recorder.clear();
    }

    @Test
    @ActivateRequestContext
    void unparsableOutputIsRecordedAsFailureNotAsCompletion() {
        assertThatThrownBy(() -> service.number("give me a number")).isInstanceOf(RuntimeException.class);

        assertThat(recorder.entries()).extracting(RecordingChatHistoryStore.Entry::type)
                .containsExactly("user", "error");
    }

    @Test
    @ActivateRequestContext
    void generatedImageEndsTheTurn() {
        Image image = service.image("draw a cat");
        assertThat(image).isNotNull();

        assertThat(recorder.entries()).extracting(RecordingChatHistoryStore.Entry::type)
                .containsExactly("user", "completed");
    }

    @Test
    @ActivateRequestContext
    void storeFailureOnAgentMessageStillClosesTheTurn() {
        recorder.failOnAgentMessage(new IOException("disk full"));

        String answer = service.chat("hello");
        assertThat(answer).isEqualTo("ok");

        assertThat(recorder.entries()).extracting(RecordingChatHistoryStore.Entry::type)
                .containsExactly("user", "completed");
    }

    @RecordChatHistory
    @RegisterAiService(chatLanguageModelSupplier = TextChatModelSupplier.class)
    interface OutcomeService {
        String chat(@UserMessage String message);

        Integer number(@UserMessage String message);

        Image image(@UserMessage String message);
    }

    @ApplicationScoped
    public static class FakeImageModel implements ImageModel {
        @Override
        public Response<Image> generate(String prompt) {
            return Response.from(Image.builder().url("https://example.com/cat.png").build());
        }
    }

    public static class TextChatModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new ChatModel() {
                @Override
                public ChatResponse doChat(ChatRequest chatRequest) {
                    return ChatResponse.builder().aiMessage(new AiMessage("ok")).build();
                }
            };
        }
    }
}
