package io.quarkiverse.langchain4j.agentic.deployment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.CompensateFor;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.ChatModelSupplier;
import dev.langchain4j.agentic.declarative.SequenceAgent;
import dev.langchain4j.agentic.declarative.ToolsSupplier;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.ToolExecution;
import io.quarkiverse.langchain4j.ToolBox;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Uni;

/**
 * Verifies the cross-agent compensation of a workflow declaring {@code compensateOnError}: when one of its agents or
 * one of their tools fails, the {@code @CompensateFor} methods of the tools executed until then run, last executed
 * first and one after the other, also for the agents of a nested workflow.
 */
public class CrossAgentCompensationTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.api-key", "whatever")
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true");

    static final List<String> LEDGER = new CopyOnWriteArrayList<>();

    /** Its compensating method takes the arguments of the tool. */
    public static class CreditService {

        @Tool("credits an account")
        public String credit(@P("amount") int amount) {
            LEDGER.add("credit:" + amount);
            return "credited " + amount;
        }

        @CompensateFor("credit")
        public void uncredit(int amount) {
            LEDGER.add("uncredit:" + amount);
        }
    }

    /**
     * A bean, used with {@code @ToolBox}: its compensating method takes the execution of the tool, and returns a
     * {@code Uni}, which does nothing until it is subscribed.
     */
    @ApplicationScoped
    public static class DebitService {

        @Tool("debits an account")
        public String debit(@P("amount") int amount) {
            LEDGER.add("debit:" + amount);
            return "debited " + amount;
        }

        @CompensateFor("debit")
        Uni<Void> undebit(ToolExecution execution) {
            return Uni.createFrom().item(new Supplier<Void>() {
                @Override
                public Void get() {
                    LEDGER.add("undo " + execution.result());
                    return null;
                }
            });
        }
    }

    /** Its compensating method returns a {@code CompletionStage}, which completes later, on another thread. */
    public static class StockService {

        @Tool("reserves the items of an order")
        public String reserve(@P("order") String order) {
            LEDGER.add("reserve:" + order);
            return "reserved " + order;
        }

        @CompensateFor("reserve")
        public CompletionStage<Void> release(String order) {
            return CompletableFuture.runAsync(new Runnable() {
                @Override
                public void run() {
                    LEDGER.add("release:" + order);
                }
            }, CompletableFuture.delayedExecutor(200, TimeUnit.MILLISECONDS));
        }
    }

    public static class CourierService {

        @Tool("books a courier")
        public String book(@P("order") String order) {
            throw new IllegalStateException("No courier is available");
        }
    }

    /** Calls a tool, then answers. */
    public static class ToolCallingChatModel implements ChatModel {

        private final String toolName;
        private final String arguments;

        public ToolCallingChatModel(String toolName, String arguments) {
            this.toolName = toolName;
            this.arguments = arguments;
        }

        @Override
        public ChatResponse doChat(ChatRequest request) {
            ChatMessage last = request.messages().get(request.messages().size() - 1);
            if (last instanceof ToolExecutionResultMessage) {
                return ChatResponse.builder().aiMessage(new AiMessage("done")).build();
            }
            ToolExecutionRequest toolRequest = ToolExecutionRequest.builder()
                    .id("call-1")
                    .name(toolName)
                    .arguments(arguments)
                    .build();
            return ChatResponse.builder().aiMessage(AiMessage.from(toolRequest)).build();
        }
    }

    public static class FailingChatModel implements ChatModel {

        @Override
        public ChatResponse doChat(ChatRequest request) {
            throw new IllegalStateException("The shipping service is not available");
        }
    }

    public interface CreditAgent {
        @UserMessage("Credit the account for the order {{order}}")
        @Agent(description = "Credits an account", outputKey = "credit")
        String credit(String order);

        @ToolsSupplier
        static Object tools() {
            return new CreditService();
        }

        @ChatModelSupplier
        static ChatModel model() {
            return new ToolCallingChatModel("credit", "{\"amount\": 100}");
        }
    }

    public interface DebitAgent {
        @UserMessage("Debit the account for the order {{order}}")
        @Agent(description = "Debits an account", outputKey = "debit")
        @ToolBox(DebitService.class)
        String debit(String order);

        @ChatModelSupplier
        static ChatModel model() {
            return new ToolCallingChatModel("debit", "{\"amount\": 100}");
        }
    }

    public interface StockAgent {
        @UserMessage("Reserve the items of the order {{order}}")
        @Agent(description = "Reserves the items of an order", outputKey = "stock")
        String reserve(String order);

        @ToolsSupplier
        static Object tools() {
            return new StockService();
        }

        @ChatModelSupplier
        static ChatModel model() {
            return new ToolCallingChatModel("reserve", "{\"order\": \"42\"}");
        }
    }

    /**
     * Only used in the nested workflow. The other agents are sub-agents of a workflow declaring the compensation, which
     * enables it on them for every workflow using them, since the agent of a leaf sub-agent is its bean.
     */
    public interface RefundAgent {
        @UserMessage("Refund the order {{order}}")
        @Agent(description = "Refunds an order", outputKey = "refund")
        String refund(String order);

        @ToolsSupplier
        static Object tools() {
            return new CreditService();
        }

        @ChatModelSupplier
        static ChatModel model() {
            return new ToolCallingChatModel("credit", "{\"amount\": 100}");
        }
    }

    /** Its model fails, so the agent does. */
    public interface ShippingAgent {
        @UserMessage("Ship the order {{order}}")
        @Agent(description = "Ships an order", outputKey = "shipping")
        String ship(String order);

        @ChatModelSupplier
        static ChatModel model() {
            return new FailingChatModel();
        }
    }

    /** Its tool fails: the error is sent to the model, which answers, so the agent does not fail. */
    public interface CourierAgent {
        @UserMessage("Book a courier for the order {{order}}")
        @Agent(description = "Books a courier", outputKey = "shipping")
        String book(String order);

        @ToolsSupplier
        static Object tools() {
            return new CourierService();
        }

        @ChatModelSupplier
        static ChatModel model() {
            return new ToolCallingChatModel("book", "{\"order\": \"42\"}");
        }
    }

    public interface Checkout {
        @SequenceAgent(outputKey = "shipping", subAgents = { CreditAgent.class, DebitAgent.class, StockAgent.class,
                ShippingAgent.class }, compensateOnError = true)
        String checkout(String order);
    }

    public interface Return {
        @SequenceAgent(outputKey = "shipping", subAgents = { RefundAgent.class, ShippingAgent.class })
        String process(String order);
    }

    /** The agents are under a nested workflow, which enables the compensation on them when it gets its parent. */
    public interface Returns {
        @SequenceAgent(outputKey = "shipping", subAgents = Return.class, compensateOnError = true)
        String process(String order);
    }

    public interface Delivery {
        @SequenceAgent(outputKey = "shipping", subAgents = { CreditAgent.class, CourierAgent.class }, compensateOnError = true)
        String deliver(String order);
    }

    /** Shares its agents with {@link Delivery}, and does not declare the compensation. */
    public interface UncompensatedDelivery {
        @SequenceAgent(outputKey = "shipping", subAgents = { CreditAgent.class, CourierAgent.class })
        String deliver(String order);
    }

    /** Does not declare the compensation, which its nested workflow does. */
    public interface Dispatch {
        @SequenceAgent(outputKey = "shipping", subAgents = Delivery.class)
        String dispatch(String order);
    }

    public static class PaymentService {

        @Tool("takes a payment")
        public String pay(@P("order") String order) {
            LEDGER.add("pay:" + order);
            return "paid " + order;
        }

        @CompensateFor("pay")
        public void refund(String order) {
            LEDGER.add("refund:" + order);
        }

        @Tool("ships an order")
        public String ship(@P("order") String order) {
            throw new IllegalStateException("No carrier is available");
        }
    }

    /** Calls both tools at once, then answers. */
    public static class PayAndShipChatModel implements ChatModel {

        @Override
        public ChatResponse doChat(ChatRequest request) {
            ChatMessage last = request.messages().get(request.messages().size() - 1);
            if (last instanceof ToolExecutionResultMessage) {
                return ChatResponse.builder().aiMessage(new AiMessage("done")).build();
            }
            return ChatResponse.builder().aiMessage(AiMessage.from(
                    ToolExecutionRequest.builder().id("call-1").name("pay").arguments("{\"order\": \"42\"}").build(),
                    ToolExecutionRequest.builder().id("call-2").name("ship").arguments("{\"order\": \"42\"}").build()))
                    .build();
        }
    }

    /** Declares the compensation itself: a failure of one of its tools compensates the other ones. */
    public interface FulfilmentAgent {
        @UserMessage("Fulfil the order {{order}}")
        @Agent(description = "Takes the payment of an order and ships it", outputKey = "shipping", compensateOnError = true)
        String fulfil(String order);

        @ToolsSupplier
        static Object tools() {
            return new PaymentService();
        }

        @ChatModelSupplier
        static ChatModel model() {
            return new PayAndShipChatModel();
        }
    }

    /** Does not declare the compensation, which its agent does. */
    public interface Fulfilment {
        @SequenceAgent(outputKey = "shipping", subAgents = FulfilmentAgent.class)
        String fulfil(String order);
    }

    /** Has the same agents under a workflow that declares the compensation and under one that does not. */
    public interface MixedDelivery {
        @SequenceAgent(outputKey = "shipping", subAgents = { Delivery.class, UncompensatedDelivery.class })
        String both(String order);
    }

    @Inject
    Checkout checkout;

    @Inject
    Returns returns;

    @Inject
    Delivery delivery;

    @Inject
    UncompensatedDelivery uncompensatedDelivery;

    @Inject
    MixedDelivery mixedDelivery;

    @Inject
    Dispatch dispatch;

    @Inject
    Fulfilment fulfilment;

    @BeforeEach
    void reset() {
        LEDGER.clear();
    }

    @Test
    void failingAgentCompensatesTheToolsOfTheWorkflow() {
        assertThatThrownBy(new ThrowingCallable() {
            @Override
            public void call() {
                checkout.checkout("42");
            }
        }).hasStackTraceContaining("The shipping service is not available");

        // each compensating method has completed before the next one runs, whatever it returns
        assertThat(LEDGER).containsExactly("credit:100", "debit:100", "reserve:42", "release:42", "undo debited 100",
                "uncredit:100");
    }

    @Test
    void failingAgentCompensatesTheToolsOfANestedWorkflow() {
        assertThatThrownBy(new ThrowingCallable() {
            @Override
            public void call() {
                returns.process("42");
            }
        }).hasStackTraceContaining("The shipping service is not available");

        assertThat(LEDGER).containsExactly("credit:100", "uncredit:100");
    }

    @Test
    void failingToolCompensatesTheToolsOfTheWorkflowAtOnce() {
        assertThat(delivery.deliver("42")).isEqualTo("done");

        assertThat(LEDGER).containsExactly("credit:100", "uncredit:100");
    }

    @Test
    void workflowWithoutCompensationKeepsTheToolsOfTheAgentsItSharesWithACompensatingOne() {
        delivery.deliver("42");
        LEDGER.clear();

        assertThat(uncompensatedDelivery.deliver("42")).isEqualTo("done");

        assertThat(LEDGER).containsExactly("credit:100");
    }

    @Test
    void onlyTheBranchDeclaringTheCompensationIsCompensated() {
        assertThat(mixedDelivery.both("42")).isEqualTo("done");

        assertThat(LEDGER).containsExactly("credit:100", "uncredit:100", "credit:100");
    }

    @Test
    void workflowWithoutCompensationCompensatesTheToolsOfANestedWorkflowDeclaringIt() {
        assertThat(dispatch.dispatch("42")).isEqualTo("done");

        assertThat(LEDGER).containsExactly("credit:100", "uncredit:100");
    }

    @Test
    void workflowWithoutCompensationCompensatesTheToolsOfAnAgentDeclaringIt() {
        assertThat(fulfilment.fulfil("42")).isEqualTo("done");

        assertThat(LEDGER).containsExactly("pay:42", "refund:42");
    }
}
