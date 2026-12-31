package io.quarkiverse.langchain4j.test.guardrails;

import static dev.langchain4j.internal.InternalStreamingChatResponseHandlerUtils.onCompleteResponse;
import static dev.langchain4j.internal.InternalStreamingChatResponseHandlerUtils.onPartialResponse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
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
import dev.langchain4j.guardrail.OutputGuardrail;
import dev.langchain4j.guardrail.OutputGuardrailException;
import dev.langchain4j.guardrail.OutputGuardrailResult;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.guardrail.OutputGuardrails;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.guardrails.OutputGuardrailAccumulator;
import io.quarkiverse.langchain4j.guardrails.OutputTokenAccumulator;
import io.quarkus.arc.Arc;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Multi;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;

/**
 * When an output guardrail of a method that returns a {@code Multi} asks for a retry or a reprompt, the next request goes
 * on with the conversation: it has the reprompt, and the tools that were already executed are not executed again.
 */
public class OutputGuardrailRepromptOnStreamedResponseTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .withApplicationRoot(new Consumer<JavaArchive>() {
                @Override
                public void accept(JavaArchive root) {
                    root.addClasses(OrderAssistant.class, AssistantWithoutMemory.class, OrderTools.class,
                            TrackingNumberRequired.class, TrackingNumberOnly.class, OneWordRequired.class,
                            SecondAnswerRequired.class, WordByWord.class, OrderModel.class, OrderModelSupplier.class,
                            Memories.class);
                }
            });

    @Inject
    OrderAssistant assistant;

    @Inject
    OrderTools tools;

    @Inject
    SecondAnswerRequired secondAnswerRequired;

    @Inject
    Memories memories;

    @BeforeEach
    void reset() {
        tools.reset();
        secondAnswerRequired.reset();
        OrderModel.REQUESTS.clear();
    }

    @Test
    @ActivateRequestContext
    void repromptIsSentToTheModel() {
        assertThat(collect(assistant.shortAnswer("order-1", "Where is order 42?"))).isEqualTo("Shipped.");

        assertThat(tools.orderStatusCalls()).isEqualTo(1);
        assertThat(OrderModel.REQUESTS).hasSize(3);
        assertThat(OrderModel.REQUESTS.get(2)).containsExactly(
                "USER: Where is order 42?",
                "AI requests: orderStatus",
                "TOOL orderStatus: SHIPPED",
                "AI: Order 42 has shipped.",
                "USER: Answer in one word.");
        assertThat(describe(memories.get("order-1").messages())).containsExactly(
                "USER: Where is order 42?",
                "AI requests: orderStatus",
                "TOOL orderStatus: SHIPPED",
                "AI: Shipped.");
    }

    @Test
    @ActivateRequestContext
    void repromptIsSentWithTheResultsOfTheToolsCalledInReply() {
        assertThat(collect(assistant.trackOrder("order-2", "Where is order 42?")))
                .isEqualTo("Order 42 has shipped, tracking number TRK-42.");

        assertThat(tools.orderStatusCalls()).isEqualTo(1);
        assertThat(OrderModel.REQUESTS).hasSize(4);
        assertThat(OrderModel.REQUESTS.get(3)).containsExactly(
                "USER: Where is order 42?",
                "AI requests: orderStatus",
                "TOOL orderStatus: SHIPPED",
                "AI: Order 42 has shipped.",
                "USER: Look up the tracking number.",
                "AI requests: trackingNumber",
                "TOOL trackingNumber: TRK-42");
        assertThat(describe(memories.get("order-2").messages())).containsExactly(
                "USER: Where is order 42?",
                "AI requests: orderStatus",
                "TOOL orderStatus: SHIPPED",
                "AI requests: trackingNumber",
                "TOOL trackingNumber: TRK-42",
                "AI: Order 42 has shipped, tracking number TRK-42.");
    }

    @Test
    @ActivateRequestContext
    void onlyTheLastRepromptIsSent() {
        assertThat(collect(assistant.trackingNumberOf("order-3", "Where is order 42?"))).isEqualTo("TRK-42");

        assertThat(OrderModel.REQUESTS).hasSize(5);
        assertThat(OrderModel.REQUESTS.get(4)).containsExactly(
                "USER: Where is order 42?",
                "AI requests: orderStatus",
                "TOOL orderStatus: SHIPPED",
                "AI requests: trackingNumber",
                "TOOL trackingNumber: TRK-42",
                "AI: Order 42 has shipped, tracking number TRK-42.",
                "USER: Answer with the tracking number only.");
    }

    @Test
    @ActivateRequestContext
    void retrySendsTheLastRequestAgain() {
        assertThat(collect(assistant.secondAnswer("order-4", "Where is order 42?"))).isEqualTo("Order 42 has shipped.");

        assertThat(tools.orderStatusCalls()).isEqualTo(1);
        assertThat(OrderModel.REQUESTS).hasSize(3);
        assertThat(OrderModel.REQUESTS.get(2)).isEqualTo(OrderModel.REQUESTS.get(1));
        assertThat(describe(memories.get("order-4").messages())).containsExactly(
                "USER: Where is order 42?",
                "AI requests: orderStatus",
                "TOOL orderStatus: SHIPPED",
                "AI: Order 42 has shipped.");
    }

    @Test
    @ActivateRequestContext
    void onlyTheLastRejectedAnswerIsStoredWhenTheRetriesAreExhausted() {
        Throwable thrown = catchThrowable(new ThrowingCallable() {
            @Override
            public void call() {
                collect(assistant.shortAnswer("order-5", "Tell me a story about order 42"));
            }
        });

        assertThat(thrown).isInstanceOf(OutputGuardrailException.class);
        assertThat(OrderModel.REQUESTS).hasSize(4);
        assertThat(describe(memories.get("order-5").messages())).containsExactly(
                "USER: Tell me a story about order 42",
                "AI: Once upon a time.");
    }

    @Test
    @ActivateRequestContext
    void repromptAfterAPartOfTheAnswer() {
        assertThat(collect(assistant.shortAnswerWordByWord("order-6", "Where is order 42?"))).isEqualTo("Shipped.");

        assertThat(tools.orderStatusCalls()).isEqualTo(1);
        // the guardrail rejected the first word already
        assertThat(OrderModel.REQUESTS.get(2)).endsWith("AI: Order ", "USER: Answer in one word.");
        assertThat(describe(memories.get("order-6").messages())).containsExactly(
                "USER: Where is order 42?",
                "AI requests: orderStatus",
                "TOOL orderStatus: SHIPPED",
                "AI: Shipped.");
    }

    @Test
    @ActivateRequestContext
    void repromptWithoutChatMemory() {
        AssistantWithoutMemory assistantWithoutMemory = AiServices.builder(AssistantWithoutMemory.class)
                .streamingChatModel(new OrderModel())
                .tools(tools)
                .build();

        assertThat(collect(assistantWithoutMemory.trackOrder("Where is order 42?")))
                .isEqualTo("Order 42 has shipped, tracking number TRK-42.");

        assertThat(tools.orderStatusCalls()).isEqualTo(1);
        assertThat(OrderModel.REQUESTS.get(3)).containsExactly(
                "USER: Where is order 42?",
                "AI requests: orderStatus",
                "TOOL orderStatus: SHIPPED",
                "AI: Order 42 has shipped.",
                "USER: Look up the tracking number.",
                "AI requests: trackingNumber",
                "TOOL trackingNumber: TRK-42");
    }

    private static String collect(Multi<String> answer) {
        return String.join("", answer.collect().asList().await().atMost(Duration.ofSeconds(10)));
    }

    private static List<String> describe(List<ChatMessage> messages) {
        List<String> descriptions = new ArrayList<>();
        for (ChatMessage message : messages) {
            if (message instanceof AiMessage aiMessage && aiMessage.hasToolExecutionRequests()) {
                descriptions.add("AI requests: " + aiMessage.toolExecutionRequests().get(0).name());
            } else if (message instanceof AiMessage aiMessage) {
                descriptions.add("AI: " + aiMessage.text());
            } else if (message instanceof ToolExecutionResultMessage result) {
                descriptions.add("TOOL " + result.toolName() + ": " + result.text());
            } else {
                descriptions.add("USER: " + ((UserMessage) message).singleText());
            }
        }
        return descriptions;
    }

    @RegisterAiService(streamingChatLanguageModelSupplier = OrderModelSupplier.class, chatMemoryProviderSupplier = Memories.class, tools = OrderTools.class)
    public interface OrderAssistant {

        @OutputGuardrails(OneWordRequired.class)
        Multi<String> shortAnswer(@MemoryId String memoryId, @dev.langchain4j.service.UserMessage String message);

        @OutputGuardrails(OneWordRequired.class)
        @OutputGuardrailAccumulator(WordByWord.class)
        Multi<String> shortAnswerWordByWord(@MemoryId String memoryId,
                @dev.langchain4j.service.UserMessage String message);

        @OutputGuardrails(TrackingNumberRequired.class)
        Multi<String> trackOrder(@MemoryId String memoryId, @dev.langchain4j.service.UserMessage String message);

        @OutputGuardrails({ TrackingNumberRequired.class, TrackingNumberOnly.class })
        Multi<String> trackingNumberOf(@MemoryId String memoryId, @dev.langchain4j.service.UserMessage String message);

        @OutputGuardrails(SecondAnswerRequired.class)
        Multi<String> secondAnswer(@MemoryId String memoryId, @dev.langchain4j.service.UserMessage String message);
    }

    // Registered so that the build knows the interface: a declarative AI service with tools needs a chat memory.
    @RegisterAiService(streamingChatLanguageModelSupplier = OrderModelSupplier.class, chatMemoryProviderSupplier = RegisterAiService.NoChatMemoryProviderSupplier.class)
    public interface AssistantWithoutMemory {

        @OutputGuardrails(TrackingNumberRequired.class)
        Multi<String> trackOrder(@dev.langchain4j.service.UserMessage String message);
    }

    @ApplicationScoped
    public static class OrderTools {

        private final AtomicInteger orderStatusCalls = new AtomicInteger();

        @Tool("Returns the status of an order")
        public String orderStatus(int orderId) {
            orderStatusCalls.incrementAndGet();
            return "SHIPPED";
        }

        @Tool("Returns the tracking number of a shipped order")
        public String trackingNumber(int orderId) {
            return "TRK-42";
        }

        int orderStatusCalls() {
            return orderStatusCalls.get();
        }

        void reset() {
            orderStatusCalls.set(0);
        }
    }

    @ApplicationScoped
    public static class TrackingNumberRequired implements OutputGuardrail {

        @Override
        public OutputGuardrailResult validate(AiMessage responseFromLLM) {
            if (responseFromLLM.text().contains("TRK-")) {
                return success();
            }
            return reprompt("No tracking number", "Look up the tracking number.");
        }
    }

    @ApplicationScoped
    public static class TrackingNumberOnly implements OutputGuardrail {

        @Override
        public OutputGuardrailResult validate(AiMessage responseFromLLM) {
            if (responseFromLLM.text().startsWith("TRK-")) {
                return success();
            }
            return reprompt("Too long", "Answer with the tracking number only.");
        }
    }

    @ApplicationScoped
    public static class OneWordRequired implements OutputGuardrail {

        @Override
        public OutputGuardrailResult validate(AiMessage responseFromLLM) {
            // the model has answered completely by the time the guardrail rejects the first word
            OrderModel.awaitResponse();
            if (!responseFromLLM.text().contains(" ")) {
                return success();
            }
            return reprompt("Too long", "Answer in one word.");
        }
    }

    @ApplicationScoped
    public static class SecondAnswerRequired implements OutputGuardrail {

        private final AtomicInteger answers = new AtomicInteger();

        @Override
        public OutputGuardrailResult validate(AiMessage responseFromLLM) {
            return answers.incrementAndGet() == 1 ? retry("Try again") : success();
        }

        void reset() {
            answers.set(0);
        }
    }

    @ApplicationScoped
    public static class WordByWord implements OutputTokenAccumulator {

        @Override
        public Multi<String> accumulate(Multi<String> tokens) {
            return tokens;
        }
    }

    public static class OrderModelSupplier implements Supplier<StreamingChatModel> {

        @Override
        public StreamingChatModel get() {
            return new OrderModel();
        }
    }

    /**
     * Looks up what it is asked for, and answers once it has the result of the tool. It answers word by word, on an
     * event loop as the Vert.x based clients of the model providers do.
     */
    public static class OrderModel implements StreamingChatModel {

        static final List<List<String>> REQUESTS = new CopyOnWriteArrayList<>();

        private static volatile CountDownLatch responded;

        static void awaitResponse() {
            try {
                assertThat(responded.await(10, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
            REQUESTS.add(describe(request.messages()));
            CountDownLatch latch = new CountDownLatch(1);
            responded = latch;
            Vertx vertx = Arc.container().instance(Vertx.class).get();
            vertx.runOnContext(new Handler<Void>() {
                @Override
                public void handle(Void ignored) {
                    AiMessage response = respond(request.messages());
                    if (response.text() != null) {
                        for (String word : response.text().split("(?<= )")) {
                            onPartialResponse(handler, word);
                        }
                    }
                    onCompleteResponse(handler, ChatResponse.builder().aiMessage(response).build());
                    latch.countDown();
                }
            });
        }

        private static AiMessage respond(List<ChatMessage> messages) {
            ChatMessage last = messages.get(messages.size() - 1);
            if (last instanceof ToolExecutionResultMessage result) {
                return AiMessage.from(result.toolName().equals("orderStatus")
                        ? "Order 42 has shipped."
                        : "Order 42 has shipped, tracking number TRK-42.");
            }
            if (((UserMessage) messages.get(0)).singleText().contains("story")) {
                return AiMessage.from("Once upon a time.");
            }
            String message = ((UserMessage) last).singleText();
            if (message.contains("one word")) {
                return AiMessage.from("Shipped.");
            }
            if (message.contains("number only")) {
                return AiMessage.from("TRK-42");
            }
            return AiMessage.from(ToolExecutionRequest.builder()
                    .id("call-" + messages.size())
                    .name(message.contains("tracking number") ? "trackingNumber" : "orderStatus")
                    .arguments("{\"orderId\": 42}")
                    .build());
        }
    }

    @ApplicationScoped
    public static class Memories implements Supplier<ChatMemoryProvider> {

        private final Map<Object, ChatMemory> memories = new ConcurrentHashMap<>();

        @Override
        public ChatMemoryProvider get() {
            return new ChatMemoryProvider() {
                @Override
                public ChatMemory get(Object memoryId) {
                    ChatMemory memory = MessageWindowChatMemory.withMaxMessages(10);
                    memories.put(memoryId, memory);
                    return memory;
                }
            };
        }

        ChatMemory get(String memoryId) {
            return memories.get(memoryId);
        }
    }
}
