package io.quarkiverse.langchain4j.test.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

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
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.ModelName;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.arc.Unremovable;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Multi;

/**
 * A streaming AI service method that selects its model with a {@link ModelName} argument sends every request of the
 * invocation to that model, the one that follows a round of tools included.
 */
public class StreamingModelNameWithToolsTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, Tools.class, DefaultModelSupplier.class, NamedModelProducer.class,
                            ToolCallingModel.class));

    static final AtomicInteger defaultModelCalls = new AtomicInteger();
    static final AtomicInteger namedModelCalls = new AtomicInteger();

    @Inject
    Assistant assistant;

    @BeforeEach
    void reset() {
        defaultModelCalls.set(0);
        namedModelCalls.set(0);
    }

    @Test
    @ActivateRequestContext
    void multi() {
        List<String> tokens = assistant.multi("hello", "named").collect().asList().await().atMost(Duration.ofSeconds(30));

        assertThat(String.join("", tokens)).isEqualTo("named: found");
        assertThat(namedModelCalls).hasValue(2);
        assertThat(defaultModelCalls).hasValue(0);
    }

    @Test
    @ActivateRequestContext
    void tokenStream() throws Exception {
        CompletableFuture<ChatResponse> completion = new CompletableFuture<>();
        assistant.tokenStream("hello", "named")
                .onPartialResponse(new Consumer<String>() {
                    @Override
                    public void accept(String token) {
                    }
                })
                .onCompleteResponse(new Consumer<ChatResponse>() {
                    @Override
                    public void accept(ChatResponse response) {
                        completion.complete(response);
                    }
                })
                .onError(new Consumer<Throwable>() {
                    @Override
                    public void accept(Throwable error) {
                        completion.completeExceptionally(error);
                    }
                })
                .start();

        assertThat(completion.get(30, TimeUnit.SECONDS).aiMessage().text()).isEqualTo("named: found");
        assertThat(namedModelCalls).hasValue(2);
        assertThat(defaultModelCalls).hasValue(0);
    }

    @RegisterAiService(streamingChatLanguageModelSupplier = DefaultModelSupplier.class, tools = Tools.class)
    public interface Assistant {

        Multi<String> multi(@UserMessage String message, @ModelName String model);

        TokenStream tokenStream(@UserMessage String message, @ModelName String model);
    }

    @ApplicationScoped
    public static class Tools {

        @Tool
        public String lookup() {
            return "found";
        }
    }

    public static class DefaultModelSupplier implements Supplier<StreamingChatModel> {
        @Override
        public StreamingChatModel get() {
            return new ToolCallingModel("default", defaultModelCalls);
        }
    }

    @Singleton
    public static class NamedModelProducer {

        @Produces
        @Singleton
        @Unremovable
        @ModelName("named")
        public StreamingChatModel named() {
            return new ToolCallingModel("named", namedModelCalls);
        }

        /**
         * An AI service with a chat model also looks its blocking counterpart up by name, to describe the invocation.
         */
        @Produces
        @Singleton
        @Unremovable
        @ModelName("named")
        public ChatModel namedBlocking() {
            return new ChatModel() {
                @Override
                public ChatResponse doChat(ChatRequest chatRequest) {
                    throw new IllegalStateException("The streaming method called the blocking model");
                }
            };
        }
    }

    /**
     * Calls the tool, then answers with its own name and the result of the tool.
     */
    public static class ToolCallingModel implements StreamingChatModel {

        private final String name;
        private final AtomicInteger calls;

        public ToolCallingModel(String name, AtomicInteger calls) {
            this.name = name;
            this.calls = calls;
        }

        @Override
        public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
            calls.incrementAndGet();
            List<ChatMessage> messages = chatRequest.messages();
            if (messages.get(messages.size() - 1) instanceof ToolExecutionResultMessage toolResult) {
                String answer = name + ": " + toolResult.text();
                handler.onPartialResponse(answer);
                handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from(answer)).build());
                return;
            }
            handler.onCompleteResponse(ChatResponse.builder()
                    .aiMessage(AiMessage.from(
                            ToolExecutionRequest.builder().id("lookup-id").name("lookup").arguments("{}").build()))
                    .build());
        }
    }
}
