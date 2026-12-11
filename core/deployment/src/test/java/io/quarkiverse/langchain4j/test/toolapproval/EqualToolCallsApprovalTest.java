package io.quarkiverse.langchain4j.test.toolapproval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.policy.PendingToolCall;
import dev.langchain4j.service.tool.policy.ToolApprovalDecision;
import dev.langchain4j.service.tool.policy.ToolApprovalRequest;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A model that sends no tool call ids can make the same call twice in one response. These are two calls: each gets its
 * own decision, and only the approved one runs, whether the tools run one after another or concurrently.
 */
public class EqualToolCallsApprovalTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, ConcurrentAssistant.class, BankTools.class,
                            TwoEqualTransfersChatModel.class, TwoEqualTransfersChatModelSupplier.class));

    @RegisterAiService(chatLanguageModelSupplier = TwoEqualTransfersChatModelSupplier.class, tools = BankTools.class)
    @ApplicationScoped
    public interface Assistant {

        Result<String> chat(@MemoryId String memoryId, @UserMessage String message);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @RegisterAiService(chatLanguageModelSupplier = TwoEqualTransfersChatModelSupplier.class, tools = BankTools.class, executeToolsConcurrently = true)
    @ApplicationScoped
    public interface ConcurrentAssistant {

        Result<String> chat(@MemoryId String memoryId, @UserMessage String message);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @Inject
    Assistant assistant;

    @Inject
    ConcurrentAssistant concurrentAssistant;

    @BeforeEach
    void reset() {
        BankTools.CALLS.clear();
    }

    @Test
    @ActivateRequestContext
    void onlyTheApprovedOneOfTwoEqualCallsRuns() {
        ToolApprovalRequest request = assistant.chat("equal", "Send 50 EUR to Bob, twice").toolApprovalRequest();
        assertThat(request.pendingToolCalls()).hasSize(2);

        Result<String> resumed = assistant.resume("equal", approveTheFirstAndRejectTheSecond(request));

        assertThat(resumed.content())
                .isEqualTo("[transferMoney: Transferred 50 EUR to Bob][transferMoney: Once is enough]");
        assertThat(BankTools.CALLS).containsExactly("transferMoney");
    }

    @Test
    @ActivateRequestContext
    void onlyTheApprovedOneOfTwoEqualCallsRunsConcurrently() {
        ToolApprovalRequest request = concurrentAssistant.chat("equal-concurrent", "Send 50 EUR to Bob, twice")
                .toolApprovalRequest();
        assertThat(request.pendingToolCalls()).hasSize(2);

        Result<String> resumed = concurrentAssistant.resume("equal-concurrent",
                approveTheFirstAndRejectTheSecond(request));

        assertThat(resumed.content())
                .isEqualTo("[transferMoney: Transferred 50 EUR to Bob][transferMoney: Once is enough]");
        assertThat(BankTools.CALLS).containsExactly("transferMoney");
    }

    private static ToolApprovalResponse approveTheFirstAndRejectTheSecond(ToolApprovalRequest request) {
        AtomicInteger position = new AtomicInteger();
        return request.decide(new Function<PendingToolCall, ToolApprovalDecision>() {
            @Override
            public ToolApprovalDecision apply(PendingToolCall call) {
                return position.getAndIncrement() == 0
                        ? ToolApprovalDecision.approve()
                        : ToolApprovalDecision.reject("Once is enough");
            }
        });
    }

    /**
     * Calls {@code transferMoney} twice with the same arguments and no ids when it gets a user message, and answers
     * with the results of the tools once it has them.
     */
    public static class TwoEqualTransfersChatModel implements ChatModel {

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            List<ChatMessage> messages = chatRequest.messages();
            ChatMessage last = messages.get(messages.size() - 1);
            if (last instanceof ToolExecutionResultMessage) {
                StringBuilder answer = new StringBuilder();
                for (ChatMessage message : messages) {
                    if (message instanceof ToolExecutionResultMessage result) {
                        answer.append('[').append(result.toolName()).append(": ").append(result.text()).append(']');
                    }
                }
                return ChatResponse.builder().aiMessage(AiMessage.from(answer.toString())).build();
            }
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from(transfer(), transfer()))
                    .build();
        }

        private static ToolExecutionRequest transfer() {
            return ToolExecutionRequest.builder().name("transferMoney")
                    .arguments("{\"recipient\":\"Bob\",\"amount\":50}").build();
        }
    }

    public static class TwoEqualTransfersChatModelSupplier implements Supplier<ChatModel> {

        @Override
        public ChatModel get() {
            return new TwoEqualTransfersChatModel();
        }
    }
}
