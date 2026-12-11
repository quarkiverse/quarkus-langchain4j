package io.quarkiverse.langchain4j.opentelemetry.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import org.awaitility.core.ThrowingRunnable;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.policy.ToolApprovalRequest;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.runtime.aiservice.AiServiceSpanAttributes;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A {@link TokenStream} that suspends for tool approval calls {@code onToolApprovalRequested} instead of
 * {@code onCompleteResponse}: the span of the AI service method has to end there, and the resume has its own span.
 */
class AiServiceSpanToolApprovalTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(new Supplier<JavaArchive>() {
                @Override
                public JavaArchive get() {
                    return ShrinkWrap.create(JavaArchive.class)
                            .addClasses(Assistant.class, BankTools.class, TransferringStreamingModel.class,
                                    TransferringStreamingModelSupplier.class, InMemorySpanExporterProducer.class);
                }
            })
            .overrideRuntimeConfigKey("quarkus.otel.bsp.schedule.delay", "PT0.001S")
            .overrideRuntimeConfigKey("quarkus.otel.traces.sampler", "always_on");

    @Inject
    InMemorySpanExporter exporter;

    @Inject
    Assistant assistant;

    @BeforeEach
    void reset() {
        exporter.reset();
        BankTools.transfers = 0;
    }

    @Test
    void tokenStreamSpanEndsWhenTheStreamSuspendsForToolApproval() throws Exception {
        Object suspended = run(assistant.chat("span", "Send 50 EUR to Bob"));

        assertThat(suspended).isInstanceOf(ToolApprovalRequest.class);
        assertThat(BankTools.transfers).isZero();
        assertThat(awaitAiServiceSpans(1).get(0).getEvents()).isEmpty();

        Object resumed = run(assistant.resume("span", ((ToolApprovalRequest) suspended).approveAll()));

        assertThat(resumed).isInstanceOf(ChatResponse.class);
        assertThat(((ChatResponse) resumed).aiMessage().text()).isEqualTo("Transferred 50 EUR to Bob");
        assertThat(BankTools.transfers).isEqualTo(1);
        // the resume is another invocation of the AI service, with its own span
        assertThat(awaitAiServiceSpans(2).get(1).getEvents()).isEmpty();
    }

    /**
     * Starts the stream and returns what ends it: the tool calls that wait for approval, or the final response.
     */
    private static Object run(TokenStream tokenStream) throws Exception {
        CompletableFuture<Object> end = new CompletableFuture<>();
        tokenStream
                .onPartialResponse(new Consumer<String>() {
                    @Override
                    public void accept(String ignored) {
                    }
                })
                .onToolApprovalRequested(new Consumer<ToolApprovalRequest>() {
                    @Override
                    public void accept(ToolApprovalRequest toolApprovalRequest) {
                        end.complete(toolApprovalRequest);
                    }
                })
                .onCompleteResponse(new Consumer<ChatResponse>() {
                    @Override
                    public void accept(ChatResponse response) {
                        end.complete(response);
                    }
                })
                .onError(new Consumer<Throwable>() {
                    @Override
                    public void accept(Throwable failure) {
                        end.completeExceptionally(failure);
                    }
                })
                .start();
        return end.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
    }

    private List<SpanData> aiServiceSpans() {
        var spans = new ArrayList<SpanData>();
        for (SpanData span : exporter.getFinishedSpanItems()) {
            if (AiServiceSpanAttributes.INVOKE_AI_SERVICE
                    .equals(span.getAttributes().get(AiServiceSpanAttributes.GEN_AI_OPERATION_NAME))) {
                spans.add(span);
            }
        }
        return spans;
    }

    private List<SpanData> awaitAiServiceSpans(int count) {
        await().atMost(TIMEOUT)
                .untilAsserted(new ThrowingRunnable() {
                    @Override
                    public void run() {
                        assertThat(aiServiceSpans())
                                .hasSize(count);
                    }
                });
        return aiServiceSpans();
    }

    @ApplicationScoped
    @RegisterAiService(streamingChatLanguageModelSupplier = TransferringStreamingModelSupplier.class, tools = BankTools.class)
    public interface Assistant {

        TokenStream chat(@MemoryId String memoryId, @UserMessage String message);

        TokenStream resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @ApplicationScoped
    public static class BankTools {

        static volatile int transfers;

        @Tool(value = "Transfers money to another account", requiresApproval = true)
        public String transferMoney(String recipient, int amount) {
            transfers++;
            return "Transferred " + amount + " EUR to " + recipient;
        }
    }

    public static class TransferringStreamingModelSupplier implements Supplier<StreamingChatModel> {

        @Override
        public StreamingChatModel get() {
            return new TransferringStreamingModel();
        }
    }

    /**
     * Calls {@code transferMoney} when it gets a user message, and answers with the result of the tool once it has it.
     */
    public static class TransferringStreamingModel implements StreamingChatModel {

        @Override
        public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
            List<ChatMessage> messages = chatRequest.messages();
            ChatMessage last = messages.get(messages.size() - 1);
            if (last instanceof ToolExecutionResultMessage result) {
                handler.onPartialResponse(result.text());
                handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from(result.text())).build());
                return;
            }
            handler.onCompleteResponse(ChatResponse.builder()
                    .aiMessage(AiMessage.from(ToolExecutionRequest.builder().id("1").name("transferMoney")
                            .arguments("{\"recipient\":\"Bob\",\"amount\":50}").build()))
                    .build());
        }
    }

    public static class InMemorySpanExporterProducer {

        @ApplicationScoped
        InMemorySpanExporter exporter() {
            return InMemorySpanExporter.create();
        }
    }
}
