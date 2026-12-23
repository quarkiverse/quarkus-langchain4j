package io.quarkiverse.langchain4j.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.Typed;
import jakarta.enterprise.inject.spi.CDI;
import jakarta.inject.Inject;

import org.eclipse.microprofile.faulttolerance.Retry;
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
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Multi;

/**
 * {@code @Retry} on {@code chat(ChatRequest)} of a model bean returned by {@code chatLanguageModelSupplier} re-sends
 * only the model request that failed, so a tool that already ran is not run again. With streaming, the provider
 * reports the failure to the handler instead of throwing, so the same annotation does not retry.
 */
public class RetryModelCallWithToolsTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, StreamingAssistant.class, MethodRetryAssistant.class,
                            SendEmailTool.class, ConfiguredChatModelProducer.class, RetryingChatModel.class,
                            RetryingChatModelSupplier.class,
                            PlainChatModelSupplier.class, RetryingStreamingChatModel.class,
                            RetryingStreamingChatModelSupplier.class));

    @RegisterAiService(chatLanguageModelSupplier = RetryingChatModelSupplier.class, tools = SendEmailTool.class)
    public interface Assistant {
        String chat(String message);
    }

    @RegisterAiService(chatLanguageModelSupplier = PlainChatModelSupplier.class, tools = SendEmailTool.class)
    public interface MethodRetryAssistant {
        @Retry(maxRetries = 2, delay = 0)
        String chat(String message);
    }

    @RegisterAiService(streamingChatLanguageModelSupplier = RetryingStreamingChatModelSupplier.class, tools = SendEmailTool.class)
    public interface StreamingAssistant {
        Multi<String> chat(String message);
    }

    @ApplicationScoped
    public static class SendEmailTool {
        static final AtomicInteger CALLS = new AtomicInteger();

        @Tool("Sends an email")
        public String sendEmail(String to) {
            CALLS.incrementAndGet();
            return "sent";
        }
    }

    /** First round asks for the tool; the next request fails once, then succeeds. */
    static ChatResponse respond(ChatRequest request, AtomicInteger calls, AtomicInteger failuresLeft) {
        calls.incrementAndGet();
        // like a real model, only look at what happened since the last user message
        List<ChatMessage> messages = request.messages();
        boolean toolResultSeen = false;
        for (ChatMessage m : messages) {
            if (m instanceof dev.langchain4j.data.message.UserMessage) {
                toolResultSeen = false;
            } else if (m instanceof ToolExecutionResultMessage) {
                toolResultSeen = true;
            }
        }
        if (!toolResultSeen) {
            return ChatResponse.builder().aiMessage(AiMessage.from(ToolExecutionRequest.builder()
                    .id("1").name("sendEmail").arguments("{\"arg0\":\"a@b.c\"}").build())).build();
        }
        if (failuresLeft.getAndDecrement() > 0) {
            throw new IllegalStateException("simulated 429");
        }
        return ChatResponse.builder().aiMessage(AiMessage.from("done")).build();
    }

    /** Stands in for the model configured in application.properties. */
    @ApplicationScoped
    public static class ConfiguredChatModelProducer {
        static final AtomicInteger CALLS = new AtomicInteger();
        static final AtomicInteger FAILURES = new AtomicInteger();

        @Produces
        @ApplicationScoped
        ChatModel configured() {
            return new ChatModel() {
                @Override
                public ChatResponse doChat(ChatRequest request) {
                    return respond(request, CALLS, FAILURES);
                }
            };
        }
    }

    /** The pattern from the fault tolerance guide: retry each model request, delegate to the configured model. */
    @ApplicationScoped
    @Typed(RetryingChatModel.class)
    public static class RetryingChatModel implements ChatModel {

        @Inject
        ChatModel delegate;

        @Override
        @Retry(maxRetries = 2, delay = 0)
        public ChatResponse chat(ChatRequest request) {
            return delegate.chat(request);
        }

        @Override
        public ChatRequestParameters defaultRequestParameters() {
            return delegate.defaultRequestParameters();
        }

        @Override
        public Set<Capability> supportedCapabilities() {
            return delegate.supportedCapabilities();
        }

        @Override
        public ModelProvider provider() {
            return delegate.provider();
        }
    }

    public static class RetryingChatModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return CDI.current().select(RetryingChatModel.class).get();
        }
    }

    public static class PlainChatModelSupplier implements Supplier<ChatModel> {
        static final AtomicInteger CALLS = new AtomicInteger();
        static final AtomicInteger FAILURES = new AtomicInteger();

        @Override
        public ChatModel get() {
            return new ChatModel() {
                @Override
                public ChatResponse doChat(ChatRequest request) {
                    return respond(request, CALLS, FAILURES);
                }
            };
        }
    }

    @ApplicationScoped
    public static class RetryingStreamingChatModel implements StreamingChatModel {
        static final AtomicInteger CALLS = new AtomicInteger();
        static final AtomicInteger FAILURES = new AtomicInteger();

        @Override
        @Retry(maxRetries = 2, delay = 0)
        public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
            StreamingChatModel.super.chat(request, handler);
        }

        @Override
        public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
            ChatResponse response;
            try {
                response = respond(request, CALLS, FAILURES);
            } catch (RuntimeException e) {
                // like real providers: the HTTP error goes to the handler, nothing is thrown
                handler.onError(e);
                return;
            }
            String text = response.aiMessage().text();
            if (text != null) {
                handler.onPartialResponse(text);
            }
            handler.onCompleteResponse(response);
        }
    }

    public static class RetryingStreamingChatModelSupplier implements Supplier<StreamingChatModel> {
        @Override
        public StreamingChatModel get() {
            return CDI.current().select(RetryingStreamingChatModel.class).get();
        }
    }

    @Inject
    Assistant assistant;

    @Inject
    MethodRetryAssistant methodRetryAssistant;

    @Inject
    StreamingAssistant streamingAssistant;

    @BeforeEach
    void reset() {
        SendEmailTool.CALLS.set(0);
        ConfiguredChatModelProducer.CALLS.set(0);
        ConfiguredChatModelProducer.FAILURES.set(1);
        PlainChatModelSupplier.CALLS.set(0);
        PlainChatModelSupplier.FAILURES.set(1);
        RetryingStreamingChatModel.CALLS.set(0);
        RetryingStreamingChatModel.FAILURES.set(1);
    }

    @Test
    @ActivateRequestContext
    void retryOnModelBeanResendsOnlyTheFailedRequest() {
        assertThat(assistant.chat("email a@b.c")).isEqualTo("done");
        assertThat(SendEmailTool.CALLS).hasValue(1);
        assertThat(ConfiguredChatModelProducer.CALLS).hasValue(3);
    }

    @Test
    @ActivateRequestContext
    void retryOnAiServiceMethodRunsTheToolAgain() {
        assertThat(methodRetryAssistant.chat("email a@b.c")).isEqualTo("done");
        assertThat(SendEmailTool.CALLS).hasValue(2);
    }

    @Test
    @ActivateRequestContext
    void retryOnStreamingModelBeanDoesNotRetryErrorsSentToTheHandler() {
        try {
            streamingAssistant.chat("email a@b.c").collect().asList().await().atMost(Duration.ofSeconds(10));
            fail("the failed request should reach the caller");
        } catch (IllegalStateException e) {
            assertThat(e).hasMessageContaining("simulated 429");
        }
        assertThat(SendEmailTool.CALLS).hasValue(1);
        assertThat(RetryingStreamingChatModel.CALLS).hasValue(2);
    }
}
