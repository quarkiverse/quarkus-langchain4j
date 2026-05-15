package io.quarkiverse.langchain4j.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.guardrail.OutputGuardrail;
import dev.langchain4j.guardrail.OutputGuardrailResult;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.chat.response.StreamingHandle;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.guardrail.OutputGuardrails;
import io.quarkiverse.langchain4j.RecordChatHistory;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.runtime.aiservice.ChatEvent;
import io.quarkiverse.langchain4j.test.streaming.StreamTestUtils;
import io.quarkus.arc.Arc;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Multi;
import io.vertx.core.Vertx;

public class RecordChatHistoryStreamingOutcomeTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(StreamingOutcomeService.class, StreamTestUtils.class, PassGuardrail.class,
                            CancellableModelSupplier.class, RecordingChatHistoryStore.class));

    @Inject
    StreamingOutcomeService service;

    @Inject
    RecordingChatHistoryStore recorder;

    @BeforeEach
    void cleanup() {
        recorder.clear();
    }

    @Test
    @ActivateRequestContext
    void tokenStreamWithOnlyCompleteHandlerRecordsFinalResponseText() {
        service.tokenStream("1", "hello")
                .onCompleteResponse(response -> {
                })
                .ignoreErrors()
                .start();

        await().atMost(10, TimeUnit.SECONDS)
                .untilAsserted(() -> assertThat(recorder.entries("agent", "completed")).hasSize(2));
        assertThat(recorder.entries("agent").get(0).message()).isEqualTo("Hi! World!");
    }

    @Test
    @ActivateRequestContext
    void cancellingThroughTheStreamingHandleRecordsCancellation() {
        service.tokenStream("2", "hello")
                .onPartialResponseWithContext(new BiConsumer<PartialResponse, PartialResponseContext>() {
                    @Override
                    public void accept(PartialResponse partialResponse, PartialResponseContext context) {
                        context.streamingHandle().cancel();
                    }
                })
                .ignoreErrors()
                .start();

        await().atMost(10, TimeUnit.SECONDS)
                .untilAsserted(() -> assertThat(recorder.entries("cancelled")).hasSize(1));
        assertThat(recorder.entries("cancelled").get(0).message()).isEqualTo("Hi!");
        assertThat(recorder.entries("completed", "error")).isEmpty();
    }

    @Test
    @ActivateRequestContext
    void tokenStreamStartFailingSynchronouslyRecordsError() {
        TokenStream stream = service.tokenStream("3", "hello").onCompleteResponse(response -> {
        });

        assertThatThrownBy(stream::start).isInstanceOf(RuntimeException.class);

        assertThat(recorder.entries()).extracting(RecordingChatHistoryStore.Entry::type)
                .containsExactly("user", "error");
    }

    @Test
    @ActivateRequestContext
    void chatEventStreamWithOutputGuardrailRecordsAgentText() {
        service.guarded("4", "hello").collect().asList().await().indefinitely();

        List<RecordingChatHistoryStore.Entry> entries = recorder.entries("agent", "completed");
        assertThat(entries).extracting(RecordingChatHistoryStore.Entry::type).containsExactly("agent", "completed");
        assertThat(entries.get(0).message()).isEqualTo("Hi! World!");
    }

    @Test
    void everySubscriptionOnTheEventLoopRecordsItsOwnTurn() throws Exception {
        Vertx vertx = Arc.container().select(Vertx.class).get();
        CountDownLatch created = new CountDownLatch(1);
        AtomicReference<Multi<String>> holder = new AtomicReference<>();
        vertx.getOrCreateContext().runOnContext(v -> {
            holder.set(service.plain("5", "hello"));
            created.countDown();
        });
        assertThat(created.await(10, TimeUnit.SECONDS)).isTrue();

        holder.get().collect().asList().await().indefinitely();
        holder.get().collect().asList().await().indefinitely();

        await().atMost(10, TimeUnit.SECONDS)
                .untilAsserted(() -> assertThat(recorder.entries("completed")).hasSize(2));
        assertThat(recorder.entries("user")).hasSize(2);
        assertThat(recorder.entries("agent")).extracting(RecordingChatHistoryStore.Entry::message)
                .containsExactly("Hi! World!", "Hi! World!");
    }

    @ApplicationScoped
    @RecordChatHistory
    @RegisterAiService(streamingChatLanguageModelSupplier = CancellableModelSupplier.class, chatMemoryProviderSupplier = StreamTestUtils.FakeMemoryProviderSupplier.class)
    interface StreamingOutcomeService {
        TokenStream tokenStream(@MemoryId String id, @UserMessage String message);

        @OutputGuardrails(PassGuardrail.class)
        Multi<ChatEvent> guarded(@MemoryId String id, @UserMessage String message);

        Multi<String> plain(@MemoryId String id, @UserMessage String message);
    }

    @ApplicationScoped
    public static class PassGuardrail implements OutputGuardrail {
        @Override
        public OutputGuardrailResult validate(AiMessage responseFromLLM) {
            return success();
        }
    }

    public static class CancellableModelSupplier implements Supplier<StreamingChatModel> {
        @Override
        public StreamingChatModel get() {
            return new StreamingChatModel() {
                @Override
                public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
                    StreamingHandle handle = new StreamingHandle() {
                        private volatile boolean cancelled;

                        @Override
                        public void cancel() {
                            cancelled = true;
                        }

                        @Override
                        public boolean isCancelled() {
                            return cancelled;
                        }
                    };
                    String text = chatRequest.messages().get(chatRequest.messages().size() - 1).toString();
                    if (text.contains("hello")) {
                        emit(handler, handle, "Hi!", " ", "World!");
                    }
                }

                private void emit(StreamingChatResponseHandler handler, StreamingHandle handle, String... chunks) {
                    for (String chunk : chunks) {
                        handler.onPartialResponse(new PartialResponse(chunk), new PartialResponseContext(handle));
                        if (handle.isCancelled()) {
                            return;
                        }
                    }
                    handler.onCompleteResponse(
                            ChatResponse.builder().aiMessage(new AiMessage("Hi! World!")).build());
                }
            };
        }
    }
}
