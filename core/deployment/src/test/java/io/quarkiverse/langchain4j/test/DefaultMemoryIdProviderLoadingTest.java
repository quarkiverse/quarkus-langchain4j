package io.quarkiverse.langchain4j.test;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.spi.DefaultMemoryIdProvider;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * {@link DefaultMemoryIdProvider} is a use-all SPI: the core extension already provides one, and other extensions
 * provide their own, so loading them must keep every implementation instead of warning that some are being ignored.
 * This test sets up another provider through {@code META-INF/services}, next to the one from the core runtime, and
 * checks that it is used and that no such warning is logged.
 */
public class DefaultMemoryIdProviderLoadingTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(new Supplier<JavaArchive>() {
                @Override
                public JavaArchive get() {
                    return ShrinkWrap.create(JavaArchive.class)
                            .addClasses(Assistant.class, MyChatModelSupplier.class, RecordingChatMemoryProvider.class,
                                    CustomDefaultMemoryIdProvider.class)
                            .addAsResource(
                                    new StringAsset(CustomDefaultMemoryIdProvider.class.getName() + "\n"),
                                    "META-INF/services/" + DefaultMemoryIdProvider.class.getName());
                }
            })
            .setLogRecordPredicate(new Predicate<LogRecord>() {
                @Override
                public boolean test(LogRecord record) {
                    return record.getLevel().intValue() >= Level.WARNING.intValue();
                }
            })
            .assertLogRecords(new Consumer<List<LogRecord>>() {
                @Override
                public void accept(List<LogRecord> records) {
                    for (LogRecord record : records) {
                        assertThat(messageOf(record))
                                .doesNotContain("Multiple implementations", "ignoring");
                    }
                }
            });

    private static String messageOf(LogRecord record) {
        StringBuilder message = new StringBuilder(String.valueOf(record.getMessage()));
        if (record.getParameters() != null) {
            for (Object parameter : record.getParameters()) {
                message.append(' ').append(parameter);
            }
        }
        return message.toString();
    }

    @Inject
    Assistant assistant;

    @Inject
    RecordingChatMemoryProvider chatMemoryProvider;

    @Test
    @ActivateRequestContext
    void additionalProviderIsUsed() {
        assertThat(assistant.chat("hello")).isEqualTo("1");

        // the custom provider is consulted before the request scope one, so its id is the one being used
        assertThat(chatMemoryProvider.memories.keySet())
                .containsExactly("custom-memory-id#" + Assistant.class.getName() + ".chat");
    }

    @RegisterAiService(chatLanguageModelSupplier = MyChatModelSupplier.class)
    public interface Assistant {

        String chat(@UserMessage String msg);
    }

    public static class CustomDefaultMemoryIdProvider implements DefaultMemoryIdProvider {

        @Override
        public int priority() {
            return DefaultMemoryIdProvider.DEFAULT_PRIORITY - 100;
        }

        @Override
        public Object getMemoryId() {
            return "custom-memory-id";
        }
    }

    public static class MyChatModelSupplier implements Supplier<ChatModel> {

        @Override
        public ChatModel get() {
            return new ChatModel() {
                @Override
                public ChatResponse doChat(ChatRequest chatRequest) {
                    return ChatResponse.builder()
                            .aiMessage(new AiMessage(String.valueOf(chatRequest.messages().size())))
                            .build();
                }
            };
        }
    }

    @Singleton
    public static class RecordingChatMemoryProvider implements ChatMemoryProvider {

        final Map<Object, ChatMemory> memories = new ConcurrentHashMap<>();

        @Override
        public ChatMemory get(Object memoryId) {
            ChatMemory memory = memories.get(memoryId);
            if (memory == null) {
                memory = MessageWindowChatMemory.builder().id(memoryId).maxMessages(10).build();
                memories.put(memoryId, memory);
            }
            return memory;
        }
    }
}
