package io.quarkiverse.langchain4j.test.guardrails;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import dev.langchain4j.guardrail.OutputGuardrailResult;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.guardrail.OutputGuardrails;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.runtime.ToolCallsLimitExceededException;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * The model can answer a reprompt of an output guardrail with tool execution requests: the tools are executed, and the
 * guardrail validates the answer that the model gives with their results.
 */
public class OutputGuardrailRepromptWithToolCallTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .withApplicationRoot(new Consumer<JavaArchive>() {
                @Override
                public void accept(JavaArchive root) {
                    root.addClasses(OrderAssistant.class, LimitedOrderAssistant.class, OrderTools.class,
                            TrackingNumberRequired.class, ParcelTrackingNumbersRequired.class, OneWordRequired.class,
                            OrderModel.class, OrderModelSupplier.class, Memories.class);
                }
            });

    @Inject
    OrderAssistant assistant;

    @Inject
    LimitedOrderAssistant limitedAssistant;

    @Inject
    OrderTools tools;

    @Inject
    Memories memories;

    @BeforeEach
    void resetTools() {
        tools.reset();
    }

    @Test
    @ActivateRequestContext
    void toolRequestedInRepromptIsExecuted() {
        assertThat(assistant.trackOrder("order-1", "Where is order 42?"))
                .isEqualTo("Order 42 has shipped, tracking number TRK-42.");
        assertThat(tools.trackingNumberCalls()).isEqualTo(1);
    }

    @Test
    @ActivateRequestContext
    void chatMemoryEndsWithAcceptedAnswer() {
        assistant.trackOrder("order-2", "Where is order 42?");

        // like the reprompt itself, its tool calls are not stored
        assertThat(describe(memories.get("order-2").messages())).containsExactly(
                "USER: Where is order 42?",
                "AI requests: [orderStatus]",
                "TOOL orderStatus: SHIPPED",
                "AI: Order 42 has shipped, tracking number TRK-42.");
    }

    @Test
    @ActivateRequestContext
    void repromptAnsweredWithText() {
        assertThat(assistant.shortAnswer("order-3", "Where is order 42?")).isEqualTo("Shipped.");
        assertThat(tools.trackingNumberCalls()).isZero();
        assertThat(describe(memories.get("order-3").messages())).containsExactly(
                "USER: Where is order 42?",
                "AI requests: [orderStatus]",
                "TOOL orderStatus: SHIPPED",
                "AI: Shipped.");
    }

    @Test
    @ActivateRequestContext
    void toolCallsLimitAppliesToRepromptAnswer() {
        Throwable thrown = catchThrowable(new ThrowingCallable() {
            @Override
            public void call() {
                limitedAssistant.trackParcels("order-4", "Where is order 42?");
            }
        });

        assertThat(thrown).isInstanceOf(ToolCallsLimitExceededException.class);
        assertThat(tools.trackingNumberCalls()).isZero();
    }

    private static List<String> describe(List<ChatMessage> messages) {
        List<String> descriptions = new ArrayList<>();
        for (ChatMessage message : messages) {
            if (message instanceof AiMessage aiMessage && aiMessage.hasToolExecutionRequests()) {
                List<String> tools = new ArrayList<>();
                for (ToolExecutionRequest request : aiMessage.toolExecutionRequests()) {
                    tools.add(request.name());
                }
                descriptions.add("AI requests: " + tools);
            } else if (message instanceof AiMessage aiMessage) {
                descriptions.add("AI: " + aiMessage.text());
            } else if (message instanceof ToolExecutionResultMessage result) {
                descriptions.add("TOOL " + result.toolName() + ": " + result.text());
            } else if (message instanceof UserMessage userMessage) {
                descriptions.add("USER: " + userMessage.singleText());
            } else {
                descriptions.add(message.type() + ": " + message);
            }
        }
        return descriptions;
    }

    @RegisterAiService(chatLanguageModelSupplier = OrderModelSupplier.class, chatMemoryProviderSupplier = Memories.class, tools = OrderTools.class)
    public interface OrderAssistant {

        @OutputGuardrails(TrackingNumberRequired.class)
        String trackOrder(@MemoryId String memoryId, @dev.langchain4j.service.UserMessage String message);

        @OutputGuardrails(OneWordRequired.class)
        String shortAnswer(@MemoryId String memoryId, @dev.langchain4j.service.UserMessage String message);
    }

    @RegisterAiService(chatLanguageModelSupplier = OrderModelSupplier.class, chatMemoryProviderSupplier = Memories.class, tools = OrderTools.class, maxToolCallsPerResponse = 1)
    public interface LimitedOrderAssistant {

        @OutputGuardrails(ParcelTrackingNumbersRequired.class)
        String trackParcels(@MemoryId String memoryId, @dev.langchain4j.service.UserMessage String message);
    }

    @ApplicationScoped
    public static class OrderTools {

        private final AtomicInteger trackingNumberCalls = new AtomicInteger();

        @Tool("Returns the status of an order")
        public String orderStatus(int orderId) {
            return "SHIPPED";
        }

        @Tool("Returns the tracking number of a shipped order")
        public String trackingNumber(int orderId) {
            trackingNumberCalls.incrementAndGet();
            return "TRK-42";
        }

        int trackingNumberCalls() {
            return trackingNumberCalls.get();
        }

        void reset() {
            trackingNumberCalls.set(0);
        }
    }

    @ApplicationScoped
    public static class TrackingNumberRequired implements OutputGuardrail {

        @Override
        public OutputGuardrailResult validate(AiMessage responseFromLLM) {
            String text = responseFromLLM.text();
            if (text != null && text.contains("TRK-")) {
                return success();
            }
            return reprompt("No tracking number", "Include the tracking number. Look it up with the trackingNumber tool.");
        }
    }

    @ApplicationScoped
    public static class ParcelTrackingNumbersRequired implements OutputGuardrail {

        @Override
        public OutputGuardrailResult validate(AiMessage responseFromLLM) {
            String text = responseFromLLM.text();
            if (text != null && text.contains("TRK-")) {
                return success();
            }
            return reprompt("No tracking number",
                    "Include the tracking number of each parcel. Look them up with the trackingNumber tool.");
        }
    }

    @ApplicationScoped
    public static class OneWordRequired implements OutputGuardrail {

        @Override
        public OutputGuardrailResult validate(AiMessage responseFromLLM) {
            String text = responseFromLLM.text();
            if (text != null && !text.contains(" ")) {
                return success();
            }
            return reprompt("Too long", "Answer in one word.");
        }
    }

    public static class OrderModelSupplier implements Supplier<ChatModel> {

        @Override
        public ChatModel get() {
            return new OrderModel();
        }
    }

    /**
     * Looks up what it is asked for, and answers once it has the result of the tool.
     */
    public static class OrderModel implements ChatModel {

        @Override
        public ChatResponse doChat(ChatRequest request) {
            ChatMessage last = request.messages().get(request.messages().size() - 1);
            if (last instanceof ToolExecutionResultMessage result) {
                return answer(result.toolName().equals("orderStatus")
                        ? "Order 42 has shipped."
                        : "Order 42 has shipped, tracking number TRK-42.");
            }
            String message = ((UserMessage) last).singleText();
            if (message.contains("each parcel")) {
                return callTools("trackingNumber", "trackingNumber");
            }
            if (message.contains("trackingNumber tool")) {
                return callTools("trackingNumber");
            }
            if (message.contains("one word")) {
                return answer("Shipped.");
            }
            return callTools("orderStatus");
        }

        private static ChatResponse answer(String text) {
            return ChatResponse.builder().aiMessage(AiMessage.from(text)).build();
        }

        private static ChatResponse callTools(String... names) {
            List<ToolExecutionRequest> requests = new ArrayList<>();
            for (String name : names) {
                requests.add(ToolExecutionRequest.builder()
                        .id(name + "-" + (requests.size() + 1))
                        .name(name)
                        .arguments("{\"orderId\": 42}")
                        .build());
            }
            return ChatResponse.builder().aiMessage(AiMessage.from(requests)).build();
        }
    }

    @ApplicationScoped
    public static class Memories implements Supplier<ChatMemoryProvider> {

        private final Map<String, ChatMemory> memories = new HashMap<>();

        @Override
        public ChatMemoryProvider get() {
            return new ChatMemoryProvider() {
                @Override
                public ChatMemory get(Object memoryId) {
                    ChatMemory memory = memories.get(memoryId.toString());
                    if (memory == null) {
                        memory = MessageWindowChatMemory.withMaxMessages(10);
                        memories.put(memoryId.toString(), memory);
                    }
                    return memory;
                }
            };
        }

        ChatMemory get(String memoryId) {
            return memories.get(memoryId);
        }
    }
}
