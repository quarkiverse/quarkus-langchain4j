package io.quarkiverse.langchain4j.test;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RecordChatHistory;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.test.streaming.StreamTestUtils;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Multi;

public class RecordChatHistoryStreamingTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(StreamingAiService.class, StreamTestUtils.class,
                            RecordingChatHistoryStore.class));

    @Inject
    StreamingAiService streamingService;

    @Inject
    RecordingChatHistoryStore recorder;

    @BeforeEach
    void cleanup() {
        recorder.clear();
    }

    @Test
    @ActivateRequestContext
    void testStreamingRecording() {
        List<String> result = streamingService.chat("123", "Say hello")
                .collect().asList().await().indefinitely();
        assertThat(result).containsExactly("Hi!", " ", "World!");

        List<RecordingChatHistoryStore.Entry> entries = recorder.entries("user", "agent", "completed");
        assertThat(entries).hasSize(3);
        assertThat(entries.get(0)).isInstanceOfSatisfying(RecordingChatHistoryStore.Entry.class, e -> {
            assertThat(e.type()).isEqualTo("user");
            assertThat(e.memoryId()).isEqualTo("123");
            assertThat(e.message()).isEqualTo("Say hello");
        });
        assertThat(entries.get(1)).isInstanceOfSatisfying(RecordingChatHistoryStore.Entry.class, e -> {
            assertThat(e.type()).isEqualTo("agent");
            assertThat(e.memoryId()).isEqualTo("123");
            assertThat(e.message()).isEqualTo("Hi! World!");
        });
        assertThat(entries.get(2)).isInstanceOfSatisfying(RecordingChatHistoryStore.Entry.class, e -> {
            assertThat(e.type()).isEqualTo("completed");
            assertThat(e.memoryId()).isEqualTo("123");
        });
    }

    @RecordChatHistory
    @RegisterAiService(streamingChatLanguageModelSupplier = StreamTestUtils.FakeStreamedChatModelSupplier.class, chatMemoryProviderSupplier = StreamTestUtils.FakeMemoryProviderSupplier.class)
    interface StreamingAiService {
        Multi<String> chat(@MemoryId String id, @UserMessage String msg);
    }
}
