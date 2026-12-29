package io.quarkiverse.langchain4j.test.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.common.annotation.RunOnVirtualThread;
import io.smallrye.mutiny.Multi;
import io.smallrye.mutiny.Uni;
import io.smallrye.mutiny.subscription.Cancellable;

/**
 * What happens to a tool that is running when the subscription to the {@code Multi} of its invocation is cancelled.
 */
public class CancelRunningToolTest {

    static final Consumer<JavaArchive> APPLICATION = new Consumer<JavaArchive>() {
        @Override
        public void accept(JavaArchive jar) {
            jar.addClasses(CancelRunningToolTest.class);
        }
    };

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest().withApplicationRoot(APPLICATION);

    @Inject
    MyAiService aiService;

    @BeforeEach
    void reset() {
        MyTools.reset();
        MyMemoryProviderSupplier.memory = MessageWindowChatMemory.withMaxMessages(10);
    }

    @Test
    @ActivateRequestContext
    void uniIsCancelled() throws InterruptedException {
        cancelWhileRunning(aiService, "uniTool");

        assertThat(MyTools.uniCancelled.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(toolResult()).isEqualTo("Tool execution was cancelled");
    }

    @Test
    @ActivateRequestContext
    void uniIsCancelledWithFlowPublisher() throws InterruptedException {
        cancelWhileRunning(Multi.createFrom().publisher(aiService.publish("uniTool")));

        assertThat(MyTools.uniCancelled.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(toolResult()).isEqualTo("Tool execution was cancelled");
    }

    @Test
    @ActivateRequestContext
    void blockingToolRunsToCompletion() throws InterruptedException {
        cancelWhileRunning(aiService, "blockingTool");
        MyTools.mayProceed.countDown();

        assertThat(toolResult()).isEqualTo("completed");
        assertThat(MyTools.interrupted.getCount()).isEqualTo(1);
    }

    static void cancelWhileRunning(MyAiService aiService, String tool) throws InterruptedException {
        cancelWhileRunning(aiService.chat(tool));
    }

    private static void cancelWhileRunning(Multi<String> stream) throws InterruptedException {
        Cancellable subscription = stream.subscribe().with(new Consumer<String>() {
            @Override
            public void accept(String chunk) {
            }
        });
        assertThat(MyTools.started.await(5, TimeUnit.SECONDS)).isTrue();
        subscription.cancel();
    }

    /**
     * Waits for the result that the chat memory gets for the tool call.
     */
    static String toolResult() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            List<ChatMessage> messages = MyMemoryProviderSupplier.memory.messages();
            if (!messages.isEmpty()
                    && messages.get(messages.size() - 1) instanceof ToolExecutionResultMessage resultMessage) {
                return resultMessage.text();
            }
            Thread.sleep(20);
        }
        throw new AssertionError("The tool call got no result");
    }

    @RegisterAiService(streamingChatLanguageModelSupplier = MyChatModelSupplier.class, chatMemoryProviderSupplier = MyMemoryProviderSupplier.class, tools = MyTools.class, executeToolsConcurrently = true)
    public interface MyAiService {

        Multi<String> chat(@dev.langchain4j.service.UserMessage String tool);

        Flow.Publisher<String> publish(@dev.langchain4j.service.UserMessage String tool);
    }

    @ApplicationScoped
    public static class MyTools {

        static volatile CountDownLatch started;
        static volatile CountDownLatch mayProceed;
        static volatile CountDownLatch interrupted;
        static volatile CountDownLatch uniCancelled;

        static void reset() {
            started = new CountDownLatch(1);
            mayProceed = new CountDownLatch(1);
            interrupted = new CountDownLatch(1);
            uniCancelled = new CountDownLatch(1);
        }

        @Tool
        public Uni<String> uniTool() {
            Uni<String> never = Uni.createFrom().nothing();
            return never.onSubscription().invoke(new Runnable() {
                @Override
                public void run() {
                    started.countDown();
                }
            }).onCancellation().invoke(new Runnable() {
                @Override
                public void run() {
                    uniCancelled.countDown();
                }
            });
        }

        @Tool
        public String blockingTool() throws InterruptedException {
            return block();
        }

        @Tool
        @RunOnVirtualThread
        public String virtualThreadTool() throws InterruptedException {
            return block();
        }

        private String block() throws InterruptedException {
            started.countDown();
            try {
                mayProceed.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                interrupted.countDown();
                throw e;
            }
            return "completed";
        }
    }

    public static class MyChatModelSupplier implements Supplier<StreamingChatModel> {

        @Override
        public StreamingChatModel get() {
            return new MyChatModel();
        }
    }

    /**
     * Calls the tool that the user message names.
     */
    public static class MyChatModel implements StreamingChatModel {

        @Override
        public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
            List<ChatMessage> messages = chatRequest.messages();
            String tool = ((UserMessage) messages.get(messages.size() - 1)).singleText();
            ChatResponse response = ChatResponse.builder()
                    .aiMessage(AiMessage.from(ToolExecutionRequest.builder().id("1").name(tool).arguments("{}").build()))
                    .build();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    handler.onCompleteResponse(response);
                }
            }).start();
        }
    }

    public static class MyMemoryProviderSupplier implements Supplier<ChatMemoryProvider> {

        static volatile ChatMemory memory;

        @Override
        public ChatMemoryProvider get() {
            return new ChatMemoryProvider() {
                @Override
                public ChatMemory get(Object memoryId) {
                    return memory;
                }
            };
        }
    }
}
