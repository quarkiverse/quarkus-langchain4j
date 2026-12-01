package io.quarkiverse.langchain4j.opentelemetry.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteToolCall;
import dev.langchain4j.model.chat.response.PartialThinking;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.service.TokenStream;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.runtime.listeners.ChatModelFirstChunkContext;
import io.quarkiverse.langchain4j.runtime.listeners.ChatModelSpanContributor;
import io.quarkiverse.langchain4j.runtime.listeners.SpanChatModelListener;
import io.quarkus.arc.Arc;
import io.quarkus.arc.InstanceHandle;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Multi;
import io.smallrye.mutiny.helpers.test.AssertSubscriber;

/**
 * The model span of a streamed AI service call records the time to the first non-empty chunk, and hands it to the
 * contributors, from a model that answers on another thread.
 */
class SpanChatModelListenerTimeToFirstChunkTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final Duration FIRST_CHUNK_DELAY = Duration.ofMillis(50);

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ListenersProcessorAbstractSpanChatModelListenerTest.appWithInMemorySpanExporter()
                    .addClasses(StreamingAssistant.class, DelayedStreamingModelSupplier.class,
                            RecordingContributor.class, Tools.class));

    @Inject
    InMemorySpanExporter exporter;

    @Inject
    StreamingAssistant assistant;

    @BeforeEach
    void reset() {
        exporter.reset();
        RecordingContributor.contexts.clear();
    }

    @Test
    void recordsTheTimeToTheFirstReasoningChunk() {
        assertThat(stream("think")).containsExactly("answer");

        Double timeToFirstChunk = awaitModelSpan().getAttributes().get(SpanChatModelListener.TIME_TO_FIRST_CHUNK);
        assertThat(timeToFirstChunk).isGreaterThanOrEqualTo(FIRST_CHUNK_DELAY.toNanos() / 1e9);
        assertThat(RecordingContributor.contexts)
                .singleElement()
                .satisfies(context -> {
                    assertThat(context.timeToFirstChunk()).isGreaterThanOrEqualTo(FIRST_CHUNK_DELAY);
                    assertThat(context.timeToFirstChunk().toNanos() / 1e9).isEqualTo(timeToFirstChunk);
                    assertThat(context.firstChunkTime()).isNotNull();
                    assertThat(context.chatRequest().messages()).isNotEmpty();
                });
    }

    @Test
    void doesNotRecordEmptyChunks() {
        assertThat(stream("empty")).contains("answer");

        Double timeToFirstChunk = awaitModelSpan().getAttributes().get(SpanChatModelListener.TIME_TO_FIRST_CHUNK);
        // the empty chunk comes first, the non-empty one after a second delay
        assertThat(timeToFirstChunk).isGreaterThanOrEqualTo(2 * FIRST_CHUNK_DELAY.toNanos() / 1e9);
        assertThat(RecordingContributor.contexts).hasSize(1);
    }

    @Test
    void doesNotRecordAResponseWithoutChunks() {
        assertThat(stream("silent")).isEmpty();

        assertThat(awaitModelSpan().getAttributes().get(SpanChatModelListener.TIME_TO_FIRST_CHUNK)).isNull();
        assertThat(RecordingContributor.contexts).isEmpty();
    }

    @Test
    void recordsTheTimeToFirstChunkOfATokenStream() throws Exception {
        CompletableFuture<ChatResponse> response = new CompletableFuture<>();
        assistant.tokenStream("think")
                .onPartialResponse(partial -> {
                })
                .onCompleteResponse(response::complete)
                .onError(response::completeExceptionally)
                .start();
        response.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);

        assertThat(awaitModelSpan().getAttributes().get(SpanChatModelListener.TIME_TO_FIRST_CHUNK))
                .isGreaterThanOrEqualTo(FIRST_CHUNK_DELAY.toNanos() / 1e9);
    }

    @Test
    void recordsEachModelCallOfAToolRoundTrip() {
        assertThat(stream("tool")).contains("answer");

        List<SpanData> spans = awaitModelSpans(2);
        assertThat(spans).allSatisfy(span -> assertThat(span.getAttributes().get(SpanChatModelListener.TIME_TO_FIRST_CHUNK))
                .isGreaterThanOrEqualTo(FIRST_CHUNK_DELAY.toNanos() / 1e9));
        assertThat(RecordingContributor.contexts).hasSize(2);
    }

    @Test
    void keepsTheTimeToFirstChunkWhenTheStreamFailsAfterIt() {
        assistant.stream("fail")
                .subscribe()
                .withSubscriber(AssertSubscriber.<String> create(Long.MAX_VALUE))
                .awaitFailure(TIMEOUT);

        SpanData span = awaitModelSpan();
        assertThat(span.getAttributes().get(SpanChatModelListener.TIME_TO_FIRST_CHUNK)).isNotNull();
        assertThat(span.getEvents()).anySatisfy(event -> assertThat(event.getName()).isEqualTo("exception"));
    }

    private List<String> stream(String message) {
        return assistant.stream(message)
                .subscribe()
                .withSubscriber(AssertSubscriber.<String> create(Long.MAX_VALUE))
                .awaitCompletion(TIMEOUT)
                .getItems();
    }

    private SpanData awaitModelSpan() {
        return awaitModelSpans(1).get(0);
    }

    private List<SpanData> awaitModelSpans(int count) {
        await().atMost(TIMEOUT).until(() -> modelSpans().size() == count);
        return modelSpans();
    }

    private List<SpanData> modelSpans() {
        return exporter.getFinishedSpanItems().stream()
                .filter(span -> "chat".equals(span.getAttributes().get(AttributeKey.stringKey("gen_ai.operation.name"))))
                .toList();
    }

    @ApplicationScoped
    @RegisterAiService(streamingChatLanguageModelSupplier = DelayedStreamingModelSupplier.class, tools = Tools.class)
    public interface StreamingAssistant {

        Multi<String> stream(@dev.langchain4j.service.UserMessage String message);

        TokenStream tokenStream(@dev.langchain4j.service.UserMessage String message);
    }

    @ApplicationScoped
    public static class Tools {

        @Tool
        public String lookup() {
            return "looked up";
        }
    }

    @ApplicationScoped
    public static class RecordingContributor implements ChatModelSpanContributor {

        static final List<ChatModelFirstChunkContext> contexts = new CopyOnWriteArrayList<>();

        @Override
        public void onFirstChunk(ChatModelFirstChunkContext firstChunkContext, Span currentSpan) {
            contexts.add(firstChunkContext);
        }
    }

    public static class DelayedStreamingModelSupplier implements Supplier<StreamingChatModel> {

        @Override
        public StreamingChatModel get() {
            return new StreamingChatModel() {

                @Override
                public List<ChatModelListener> listeners() {
                    return Arc.container().listAll(ChatModelListener.class).stream()
                            .map(InstanceHandle::get)
                            .toList();
                }

                @Override
                public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
                    var messages = chatRequest.messages();
                    String message = messages.get(messages.size() - 1) instanceof ToolExecutionResultMessage
                            ? "after-tool"
                            : ((dev.langchain4j.data.message.UserMessage) messages.get(messages.size() - 1)).singleText();
                    Thread.ofPlatform().start(() -> answer(message, handler));
                }
            };
        }

        private static void answer(String message, StreamingChatResponseHandler handler) {
            try {
                Thread.sleep(FIRST_CHUNK_DELAY);
                switch (message) {
                    case "think" -> {
                        handler.onPartialThinking(new PartialThinking("hmm"));
                        handler.onPartialResponse("answer");
                    }
                    case "empty" -> {
                        handler.onPartialResponse("");
                        Thread.sleep(FIRST_CHUNK_DELAY);
                        handler.onPartialResponse("answer");
                    }
                    case "tool" -> {
                        ToolExecutionRequest toolCall = ToolExecutionRequest.builder()
                                .id("1").name("lookup").arguments("{}").build();
                        handler.onCompleteToolCall(new CompleteToolCall(0, toolCall));
                        handler.onCompleteResponse(ChatResponse.builder()
                                .aiMessage(AiMessage.from(List.of(toolCall)))
                                .build());
                        return;
                    }
                    case "after-tool" -> handler.onPartialResponse("answer");
                    case "fail" -> {
                        handler.onPartialResponse("partial");
                        handler.onError(new RuntimeException("--stream failed--"));
                        return;
                    }
                    default -> {
                    }
                }
                handler.onCompleteResponse(ChatResponse.builder()
                        .aiMessage(AiMessage.from("answer"))
                        .build());
            } catch (Exception e) {
                handler.onError(e);
            }
        }
    }
}
