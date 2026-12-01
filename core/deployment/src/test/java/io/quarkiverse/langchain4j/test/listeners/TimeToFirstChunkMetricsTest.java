package io.quarkiverse.langchain4j.test.listeners;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.ChatRequestOptions;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.DefaultChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteToolCall;
import dev.langchain4j.model.chat.response.PartialToolCall;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.quarkiverse.langchain4j.runtime.listeners.FirstChunkNotifier;
import io.quarkiverse.langchain4j.runtime.listeners.MetricsChatModelListener;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Exercises the {@code gen_ai.client.inference.time_to_first_chunk} timer of the wired {@link MetricsChatModelListener}
 * with streamed calls made through {@link FirstChunkNotifier}.
 */
class TimeToFirstChunkMetricsTest {

    private static final String METER = "gen_ai.client.inference.time_to_first_chunk";
    private static final Duration FIRST_CHUNK_DELAY = Duration.ofMillis(20);

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class));

    @Inject
    MetricsChatModelListener listener;

    @BeforeAll
    static void addSimpleRegistry() {
        Metrics.globalRegistry.add(new SimpleMeterRegistry());
    }

    @BeforeEach
    void clearMeters() {
        Metrics.globalRegistry.find(METER).timers().forEach(Metrics.globalRegistry::remove);
    }

    @Test
    void recordsTheFirstChunkOnce() {
        FirstChunkNotifier.chat(model(true), request("first-chunk-model"), new NoOpHandler());

        Timer timer = Metrics.globalRegistry.find(METER)
                .tag("gen_ai.request.model", "first-chunk-model")
                .timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(1);
        assertThat(timer.totalTime(TimeUnit.NANOSECONDS)).isGreaterThanOrEqualTo(FIRST_CHUNK_DELAY.toNanos());
    }

    @Test
    void countsAPartialToolCallAsAChunk() {
        StreamingChatModel model = new TestModel(List.of(listener)) {
            @Override
            public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
                handler.onPartialToolCall(PartialToolCall.builder().index(0).id("1").name("tool").partialArguments("{")
                        .build());
                handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("done")).build());
            }
        };

        FirstChunkNotifier.chat(model, request("partial-tool-call-model"), new NoOpHandler());

        assertThat(Metrics.globalRegistry.find(METER).tag("gen_ai.request.model", "partial-tool-call-model").timer())
                .isNotNull();
    }

    @Test
    void runsTheOtherCallbacksWhenOneThrows() {
        List<String> calls = new ArrayList<>();
        ChatModelListener throwing = new ChatModelListener() {
            @Override
            public void onRequest(ChatModelRequestContext requestContext) {
                FirstChunkNotifier.onFirstChunk(requestContext, () -> {
                    throw new IllegalStateException("--callback failed--");
                });
            }
        };
        ChatModelListener recording = new ChatModelListener() {
            @Override
            public void onRequest(ChatModelRequestContext requestContext) {
                FirstChunkNotifier.onFirstChunk(requestContext, () -> calls.add("callback"));
            }
        };
        StreamingChatModel model = new TestModel(List.of(throwing, recording)) {
            @Override
            public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
                handler.onPartialResponse("hello");
                handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("hello")).build());
            }
        };

        FirstChunkNotifier.chat(model, request("throwing-model"), new NoOpHandler() {
            @Override
            public void onPartialResponse(String partialResponse) {
                calls.add(partialResponse);
            }
        });

        assertThat(calls).containsExactly("callback", "hello");
    }

    @Test
    void doesNotRecordABlockingModelCalledFromWithinTheStreamedCall() {
        ChatModel blocking = blockingModel();
        StreamingChatModel streaming = new TestModel(List.of(listener)) {
            @Override
            public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
                blocking.chat(request("blocking-model"));
                handler.onPartialResponse("hello");
                handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("hello")).build());
            }
        };

        FirstChunkNotifier.chat(streaming, request("delegating-model"), new NoOpHandler());

        assertThat(timer("delegating-model").count()).isEqualTo(1);
        assertThat(timer("blocking-model")).isNull();
    }

    @Test
    void doesNotRecordABlockingModelCalledByAnEarlierListener() {
        ChatModel blocking = blockingModel();
        ChatModelListener callingTheBlockingModel = new ChatModelListener() {
            @Override
            public void onRequest(ChatModelRequestContext requestContext) {
                blocking.chat(request("blocking-model"));
            }
        };
        StreamingChatModel streaming = new TestModel(List.of(callingTheBlockingModel, listener)) {
            @Override
            public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
                handler.onPartialResponse("hello");
                handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("hello")).build());
            }
        };

        FirstChunkNotifier.chat(streaming, request("streaming-model"), new NoOpHandler());

        assertThat(timer("streaming-model").count()).isEqualTo(1);
        assertThat(timer("blocking-model")).isNull();
    }

    @Test
    void recordsADelegateCalledWithTheOptionsOnAnotherThread() throws Exception {
        StreamingChatModel delegate = model(true);
        StreamingChatModel wrapper = new StreamingChatModel() {
            @Override
            public void chat(ChatRequest chatRequest, ChatRequestOptions options, StreamingChatResponseHandler handler) {
                new Thread(() -> delegate.chat(chatRequest, options, handler)).start();
            }
        };
        RecordingHandler handler = new RecordingHandler();

        FirstChunkNotifier.chat(wrapper, request("delegate-model"), handler);

        assertThat(handler.awaitChunks()).containsExactly("hello", " world");
        assertThat(timer("delegate-model").count()).isEqualTo(1);
    }

    @Test
    void doesNotObserveAModelThatOverridesTheCallWithoutOptions() throws Exception {
        StreamingChatModel delegate = model(true);
        List<StreamingChatResponseHandler> handlers = new ArrayList<>();
        StreamingChatModel wrapper = new StreamingChatModel() {
            @Override
            public void chat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
                handlers.add(handler);
                new Thread(() -> delegate.chat(chatRequest, handler)).start();
            }
        };
        RecordingHandler handler = new RecordingHandler();

        FirstChunkNotifier.chat(wrapper, request("delegate-model"), handler);

        assertThat(handler.awaitChunks()).containsExactly("hello", " world");
        assertThat(handlers).containsExactly(handler);
        assertThat(Metrics.globalRegistry.find(METER).timers()).isEmpty();
    }

    @Test
    void countsACompleteToolCallAsAChunk() {
        StreamingChatModel model = new TestModel(List.of(listener)) {
            @Override
            public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
                ToolExecutionRequest toolCall = ToolExecutionRequest.builder().id("1").name("tool").arguments("{}").build();
                handler.onCompleteToolCall(new CompleteToolCall(0, toolCall));
                handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from(List.of(toolCall))).build());
            }
        };

        FirstChunkNotifier.chat(model, request("tool-call-model"), new NoOpHandler());

        assertThat(Metrics.globalRegistry.find(METER).tag("gen_ai.request.model", "tool-call-model").timer())
                .isNotNull()
                .extracting(Timer::count)
                .isEqualTo(1L);
    }

    @Test
    void doesNotRecordAResponseWithoutChunks() {
        FirstChunkNotifier.chat(model(false), request("silent-model"), new NoOpHandler());

        assertThat(Metrics.globalRegistry.find(METER).timers()).isEmpty();
    }

    @Test
    void doesNotRecordCallsMadeDirectlyOnTheModel() {
        model(true).chat(request("direct-model"), new NoOpHandler());

        assertThat(Metrics.globalRegistry.find(METER).timers()).isEmpty();
    }

    private ChatModel blockingModel() {
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest chatRequest) {
                return ChatResponse.builder().aiMessage(AiMessage.from("blocking")).build();
            }

            @Override
            public List<ChatModelListener> listeners() {
                return List.of(listener);
            }
        };
    }

    private static Timer timer(String requestModel) {
        return Metrics.globalRegistry.find(METER).tag("gen_ai.request.model", requestModel).timer();
    }

    private StreamingChatModel model(boolean streamsText) {
        return new TestModel(List.of(listener)) {
            @Override
            public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
                if (streamsText) {
                    try {
                        Thread.sleep(FIRST_CHUNK_DELAY);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    handler.onPartialResponse("hello");
                    handler.onPartialResponse(" world");
                }
                handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("hello world")).build());
            }
        };
    }

    private static ChatRequest request(String modelName) {
        return ChatRequest.builder()
                .messages(UserMessage.from("hello"))
                .parameters(DefaultChatRequestParameters.builder().modelName(modelName).build())
                .build();
    }

    abstract static class TestModel implements StreamingChatModel {

        private final List<ChatModelListener> listeners;

        TestModel(List<ChatModelListener> listeners) {
            this.listeners = listeners;
        }

        @Override
        public List<ChatModelListener> listeners() {
            return listeners;
        }
    }

    static class NoOpHandler implements StreamingChatResponseHandler {

        @Override
        public void onPartialResponse(String partialResponse) {
        }

        @Override
        public void onCompleteResponse(ChatResponse completeResponse) {
        }

        @Override
        public void onError(Throwable error) {
        }
    }

    static class RecordingHandler extends NoOpHandler {

        private final List<String> chunks = new CopyOnWriteArrayList<>();
        private final CountDownLatch completed = new CountDownLatch(1);

        @Override
        public void onPartialResponse(String partialResponse) {
            chunks.add(partialResponse);
        }

        @Override
        public void onCompleteResponse(ChatResponse completeResponse) {
            completed.countDown();
        }

        List<String> awaitChunks() throws InterruptedException {
            assertThat(completed.await(10, TimeUnit.SECONDS)).isTrue();
            return chunks;
        }
    }
}
