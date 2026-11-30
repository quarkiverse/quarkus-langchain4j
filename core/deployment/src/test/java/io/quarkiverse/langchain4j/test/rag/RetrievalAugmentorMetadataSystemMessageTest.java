package io.quarkiverse.langchain4j.test.rag;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.rag.AugmentationRequest;
import dev.langchain4j.rag.AugmentationResult;
import dev.langchain4j.rag.RetrievalAugmentor;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.query.Metadata;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.arc.Arc;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Plain LangChain4j hands the effective {@link dev.langchain4j.data.message.SystemMessage} of an AI service
 * invocation to the {@link RetrievalAugmentor} through {@link Metadata#systemMessage()}, so query transformers,
 * routers and content retrievers (e.g. {@code DecisionModelQueryRouter}) can take the system prompt into account.
 * The extension builds the {@link Metadata} itself and has to pass the system message along too.
 */
public class RetrievalAugmentorMetadataSystemMessageTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(MyAiService.class, MyChatModel.class, MyChatModelSupplier.class,
                            MyMemoryProviderSupplier.class, RecordingRetrievalAugmentor.class, MetadataRecorder.class));

    @Inject
    MyAiService service;

    @Inject
    MetadataRecorder recorder;

    @BeforeEach
    void clearRecorder() {
        recorder.clear();
    }

    @Test
    @ActivateRequestContext
    void systemMessageFromAnnotationReachesTheRetrievalAugmentor() {
        assertThat(service.withSystemMessage("1", "foo")).isEqualTo("Hi!");

        assertThat(recorder.all()).hasSize(1);
        Metadata metadata = recorder.all().get(0);

        assertThat(metadata.chatMessage())
                .isInstanceOf(dev.langchain4j.data.message.UserMessage.class)
                .extracting(m -> ((dev.langchain4j.data.message.UserMessage) m).singleText())
                .isEqualTo("foo");
        assertThat(metadata.systemMessage()).isNotNull();
        assertThat(metadata.systemMessage().text()).isEqualTo("You are a pirate.");
        assertThat(metadata.chatMemoryId()).isEqualTo("1");
    }

    @Test
    @ActivateRequestContext
    void templatedSystemMessageIsRenderedBeforeReachingTheRetrievalAugmentor() {
        assertThat(service.withTemplatedSystemMessage("2", "Jan", "foo")).isEqualTo("Hi!");

        assertThat(recorder.all()).hasSize(1);
        Metadata metadata = recorder.all().get(0);

        assertThat(metadata.systemMessage()).isNotNull();
        assertThat(metadata.systemMessage().text()).isEqualTo("You are talking to Jan.");
    }

    @Test
    @ActivateRequestContext
    void noSystemMessageMeansNullInTheMetadata() {
        assertThat(service.withoutSystemMessage("3", "foo")).isEqualTo("Hi!");

        assertThat(recorder.all()).hasSize(1);
        Metadata metadata = recorder.all().get(0);

        assertThat(metadata.systemMessage()).isNull();
        assertThat(metadata.chatMemoryId()).isEqualTo("3");
    }

    @RegisterAiService(chatLanguageModelSupplier = MyChatModelSupplier.class, chatMemoryProviderSupplier = MyMemoryProviderSupplier.class, retrievalAugmentor = RecordingRetrievalAugmentor.class)
    public interface MyAiService {

        @SystemMessage("You are a pirate.")
        String withSystemMessage(@MemoryId String id, @UserMessage String message);

        @SystemMessage("You are talking to {name}.")
        String withTemplatedSystemMessage(@MemoryId String id, @V("name") String name, @UserMessage String message);

        String withoutSystemMessage(@MemoryId String id, @UserMessage String message);
    }

    public static class MyChatModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new MyChatModel();
        }
    }

    public static class MyChatModel implements ChatModel {
        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            return ChatResponse.builder().aiMessage(new AiMessage("Hi!")).build();
        }
    }

    public static class MyMemoryProviderSupplier implements Supplier<ChatMemoryProvider> {
        @Override
        public ChatMemoryProvider get() {
            return new ChatMemoryProvider() {
                @Override
                public ChatMemory get(Object memoryId) {
                    return new MessageWindowChatMemory.Builder().maxMessages(5).build();
                }
            };
        }
    }

    @Singleton
    public static class MetadataRecorder {

        private final List<Metadata> all = new CopyOnWriteArrayList<>();

        void add(Metadata metadata) {
            all.add(metadata);
        }

        void clear() {
            all.clear();
        }

        List<Metadata> all() {
            return all;
        }
    }

    public static class RecordingRetrievalAugmentor implements Supplier<RetrievalAugmentor> {

        @Override
        public RetrievalAugmentor get() {
            return new RetrievalAugmentor() {
                @Override
                public AugmentationResult augment(AugmentationRequest augmentationRequest) {
                    Arc.container().instance(MetadataRecorder.class).get().add(augmentationRequest.metadata());
                    ChatMessage augmented = dev.langchain4j.data.message.UserMessage.userMessage("augmented");
                    return new AugmentationResult(augmented, List.of(Content.from("content1")));
                }
            };
        }
    }
}
