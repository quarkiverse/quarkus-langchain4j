package io.quarkiverse.langchain4j.test;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.eclipse.microprofile.faulttolerance.Retry;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RecordChatHistory;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A fault tolerance retry re-invokes the AI service method, so every attempt is a turn of its own with its own
 * invocation id.
 */
public class RecordChatHistoryFaultToleranceTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(RetryingService.class, FlakyModelSupplier.class, RecordingChatHistoryStore.class));

    static final AtomicInteger FAILURES = new AtomicInteger();

    @Inject
    RetryingService service;

    @Inject
    RecordingChatHistoryStore recorder;

    @BeforeEach
    void cleanup() {
        recorder.clear();
    }

    @Test
    @ActivateRequestContext
    void everyAttemptIsATurnWithItsOwnTerminalCallback() {
        FAILURES.set(2);

        assertThat(service.chat("hello")).isEqualTo("ok");

        List<RecordingChatHistoryStore.Entry> entries = recorder.entries();
        assertThat(entries).extracting(RecordingChatHistoryStore.Entry::type)
                .containsExactly("user", "error", "user", "error", "user", "agent", "completed");
        assertThat(recorder.entries("user")).extracting(entry -> entry.context().invocationId()).doesNotHaveDuplicates();
    }

    @RecordChatHistory
    @RegisterAiService(chatLanguageModelSupplier = FlakyModelSupplier.class)
    public interface RetryingService {

        @Retry(maxRetries = 2, delay = 10)
        String chat(@UserMessage String message);
    }

    public static class FlakyModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new ChatModel() {
                @Override
                public ChatResponse doChat(ChatRequest request) {
                    if (FAILURES.getAndDecrement() > 0) {
                        throw new IllegalStateException("simulated model failure");
                    }
                    return ChatResponse.builder().aiMessage(AiMessage.from("ok")).build();
                }
            };
        }
    }
}
