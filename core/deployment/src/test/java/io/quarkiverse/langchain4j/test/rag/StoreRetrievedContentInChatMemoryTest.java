package io.quarkiverse.langchain4j.test.rag;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.rag.AugmentationRequest;
import dev.langchain4j.rag.AugmentationResult;
import dev.langchain4j.rag.RetrievalAugmentor;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.MemoryId;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Multi;

/**
 * {@code AiServices.storeRetrievedContentInChatMemory(false)} (or the same attribute on {@code @RegisterAiService}) must
 * store only the <em>original</em> user message in chat memory while still sending the RAG-augmented message to the
 * model, as upstream does. The default ({@code true}) keeps storing the augmented message.
 */
public class StoreRetrievedContentInChatMemoryTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, StreamingAssistant.class, DeclarativeAssistant.class, ModelSupplier.class,
                            StreamingModelSupplier.class, MemoryProviderSupplier.class, AugmentorSupplier.class));

    static final String RETRIEVED = "retrieved: secret context";

    static final List<ChatRequest> REQUESTS = new CopyOnWriteArrayList<>();
    static final Map<Object, ChatMemory> MEMORIES = new ConcurrentHashMap<>();

    static final ChatMemoryProvider MEMORY_PROVIDER = memoryId -> MEMORIES.computeIfAbsent(memoryId,
            id -> MessageWindowChatMemory.withMaxMessages(10));

    static final RetrievalAugmentor AUGMENTOR = new RetrievalAugmentor() {
        @Override
        public AugmentationResult augment(AugmentationRequest request) {
            UserMessage original = (UserMessage) request.chatMessage();
            return AugmentationResult.builder()
                    .chatMessage(UserMessage.from(original.singleText() + "\n\n" + RETRIEVED))
                    .contents(List.of(Content.from("secret context")))
                    .build();
        }
    };

    // Registered declaratively only so that the build knows the interfaces; the tests build them programmatically.
    @RegisterAiService(chatLanguageModelSupplier = ModelSupplier.class, chatMemoryProviderSupplier = MemoryProviderSupplier.class)
    public interface Assistant {
        String chat(@MemoryId String memoryId, @dev.langchain4j.service.UserMessage String message);
    }

    @RegisterAiService(streamingChatLanguageModelSupplier = StreamingModelSupplier.class, chatMemoryProviderSupplier = MemoryProviderSupplier.class)
    public interface StreamingAssistant {
        Multi<String> chat(@MemoryId String memoryId, @dev.langchain4j.service.UserMessage String message);
    }

    @RegisterAiService(chatLanguageModelSupplier = ModelSupplier.class, chatMemoryProviderSupplier = MemoryProviderSupplier.class, retrievalAugmentor = AugmentorSupplier.class, storeRetrievedContentInChatMemory = false)
    public interface DeclarativeAssistant {
        String chat(@MemoryId String memoryId, @dev.langchain4j.service.UserMessage String message);
    }

    public static class AugmentorSupplier implements Supplier<RetrievalAugmentor> {
        @Override
        public RetrievalAugmentor get() {
            return AUGMENTOR;
        }
    }

    public static class ModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new RecordingChatModel();
        }
    }

    public static class StreamingModelSupplier implements Supplier<StreamingChatModel> {
        @Override
        public StreamingChatModel get() {
            return new RecordingStreamingChatModel();
        }
    }

    public static class MemoryProviderSupplier implements Supplier<ChatMemoryProvider> {
        @Override
        public ChatMemoryProvider get() {
            return MEMORY_PROVIDER;
        }
    }

    @Inject
    DeclarativeAssistant declarativeAssistant;

    @BeforeEach
    void reset() {
        REQUESTS.clear();
        MEMORIES.clear();
    }

    @Test
    @ActivateRequestContext
    void blockingMethodStoresOnlyTheOriginalUserMessageWhenDisabled() {
        Assistant assistant = AiServices.builder(Assistant.class)
                .chatModel(new RecordingChatModel())
                .chatMemoryProvider(MEMORY_PROVIDER)
                .retrievalAugmentor(AUGMENTOR)
                .storeRetrievedContentInChatMemory(false)
                .build();

        assertThat(assistant.chat("memory-1", "hello")).isEqualTo("Hi!");

        // the model still receives the augmented message
        assertThat(REQUESTS).hasSize(1);
        assertThat(lastUserMessageText(REQUESTS.get(0))).isEqualTo("hello\n\n" + RETRIEVED);

        // but only the original one is stored
        List<ChatMessage> stored = MEMORIES.get("memory-1").messages();
        assertThat(stored).hasSize(2);
        assertThat(((UserMessage) stored.get(0)).singleText()).isEqualTo("hello");
        assertThat(((AiMessage) stored.get(1)).text()).isEqualTo("Hi!");

        // and the retrieved content of the first turn is not sent again on the next turn
        assertThat(assistant.chat("memory-1", "again")).isEqualTo("Hi!");
        assertThat(REQUESTS).hasSize(2);
        List<ChatMessage> secondTurn = REQUESTS.get(1).messages();
        assertThat(secondTurn).hasSize(3);
        assertThat(((UserMessage) secondTurn.get(0)).singleText()).isEqualTo("hello");
        assertThat(((UserMessage) secondTurn.get(2)).singleText()).isEqualTo("again\n\n" + RETRIEVED);
    }

    @Test
    @ActivateRequestContext
    void streamingMethodStoresOnlyTheOriginalUserMessageWhenDisabled() {
        StreamingAssistant assistant = AiServices.builder(StreamingAssistant.class)
                .streamingChatModel(new RecordingStreamingChatModel())
                .chatMemoryProvider(MEMORY_PROVIDER)
                .retrievalAugmentor(AUGMENTOR)
                .storeRetrievedContentInChatMemory(false)
                .build();

        List<String> tokens = assistant.chat("memory-2", "hello")
                .collect().asList()
                .await().atMost(Duration.ofSeconds(10));

        assertThat(String.join("", tokens)).isEqualTo("Hi!");
        assertThat(REQUESTS).hasSize(1);
        assertThat(lastUserMessageText(REQUESTS.get(0))).isEqualTo("hello\n\n" + RETRIEVED);

        List<ChatMessage> stored = MEMORIES.get("memory-2").messages();
        assertThat(stored).hasSize(2);
        assertThat(((UserMessage) stored.get(0)).singleText()).isEqualTo("hello");
        assertThat(((AiMessage) stored.get(1)).text()).isEqualTo("Hi!");
    }

    @Test
    @ActivateRequestContext
    void declarativeServiceStoresOnlyTheOriginalUserMessageWhenDisabled() {
        assertThat(declarativeAssistant.chat("memory-4", "hello")).isEqualTo("Hi!");

        assertThat(REQUESTS).hasSize(1);
        assertThat(lastUserMessageText(REQUESTS.get(0))).isEqualTo("hello\n\n" + RETRIEVED);

        List<ChatMessage> stored = MEMORIES.get("memory-4").messages();
        assertThat(stored).hasSize(2);
        assertThat(((UserMessage) stored.get(0)).singleText()).isEqualTo("hello");
    }

    @Test
    @ActivateRequestContext
    void augmentedUserMessageIsStoredByDefault() {
        Assistant assistant = AiServices.builder(Assistant.class)
                .chatModel(new RecordingChatModel())
                .chatMemoryProvider(MEMORY_PROVIDER)
                .retrievalAugmentor(AUGMENTOR)
                .build();

        assertThat(assistant.chat("memory-3", "hello")).isEqualTo("Hi!");

        assertThat(REQUESTS).hasSize(1);
        assertThat(lastUserMessageText(REQUESTS.get(0))).isEqualTo("hello\n\n" + RETRIEVED);

        List<ChatMessage> stored = MEMORIES.get("memory-3").messages();
        assertThat(stored).hasSize(2);
        assertThat(((UserMessage) stored.get(0)).singleText()).isEqualTo("hello\n\n" + RETRIEVED);
    }

    static String lastUserMessageText(ChatRequest request) {
        List<ChatMessage> messages = request.messages();
        return ((UserMessage) messages.get(messages.size() - 1)).singleText();
    }

    static class RecordingChatModel implements ChatModel {
        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            REQUESTS.add(chatRequest);
            return ChatResponse.builder().aiMessage(AiMessage.from("Hi!")).build();
        }
    }

    static class RecordingStreamingChatModel implements StreamingChatModel {
        @Override
        public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
            REQUESTS.add(chatRequest);
            handler.onPartialResponse("Hi!");
            handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("Hi!")).build());
        }
    }
}
