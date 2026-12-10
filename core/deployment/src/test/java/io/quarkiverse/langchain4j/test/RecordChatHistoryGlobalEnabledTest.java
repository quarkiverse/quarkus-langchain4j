package io.quarkiverse.langchain4j.test;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.function.Supplier;

import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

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
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

public class RecordChatHistoryGlobalEnabledTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(SyncAiService.class, FakeChatModelSupplier.class,
                            RecordingChatHistoryStore.class))
            .overrideConfigKey("quarkus.langchain4j.chat-history-enabled", "true");

    @Inject
    SyncAiService syncService;

    @Inject
    RecordingChatHistoryStore recorder;

    @BeforeEach
    void cleanup() {
        recorder.clear();
    }

    @Test
    @ActivateRequestContext
    void testGlobalConfigEnablesRecordingWithoutAnnotation() {
        String result = syncService.chat("hello global");
        assertThat(result).isEqualTo("Echo: hello global");

        List<RecordingChatHistoryStore.Entry> entries = recorder.entries("user", "agent", "completed");
        assertThat(entries).hasSize(3);
        assertThat(entries.get(0)).isInstanceOfSatisfying(RecordingChatHistoryStore.Entry.class, e -> {
            assertThat(e.type()).isEqualTo("user");
            assertThat(e.memoryId()).isEqualTo("default");
            assertThat(e.message()).isEqualTo("hello global");
        });
        assertThat(entries.get(1)).isInstanceOfSatisfying(RecordingChatHistoryStore.Entry.class, e -> {
            assertThat(e.type()).isEqualTo("agent");
            assertThat(e.memoryId()).isEqualTo("default");
            assertThat(e.message()).isEqualTo("Echo: hello global");
        });
        assertThat(entries.get(2)).isInstanceOfSatisfying(RecordingChatHistoryStore.Entry.class, e -> {
            assertThat(e.type()).isEqualTo("completed");
            assertThat(e.memoryId()).isEqualTo("default");
        });
    }

    @RegisterAiService(chatLanguageModelSupplier = FakeChatModelSupplier.class, chatMemoryProviderSupplier = RegisterAiService.NoChatMemoryProviderSupplier.class)
    interface SyncAiService {
        @UserMessage("{msg}")
        String chat(String msg);
    }

    public static class FakeChatModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new ChatModel() {
                @Override
                public ChatResponse doChat(ChatRequest chatRequest) {
                    var lastMsg = chatRequest.messages().get(chatRequest.messages().size() - 1);
                    String userText = (lastMsg instanceof dev.langchain4j.data.message.UserMessage um) ? um.singleText()
                            : lastMsg.toString();
                    return ChatResponse.builder().aiMessage(new AiMessage("Echo: " + userText)).build();
                }
            };
        }
    }
}
