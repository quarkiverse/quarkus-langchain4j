package io.quarkiverse.langchain4j.test.toolapproval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.policy.PendingToolCall;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import dev.langchain4j.service.tool.policy.ToolCallApprover;
import dev.langchain4j.service.tool.policy.ToolCallApproverDecision;
import dev.langchain4j.service.tool.policy.ToolCallApproverRequest;
import dev.langchain4j.service.tool.policy.ToolCallApproverResult;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A {@link ToolCallApprover} bean decides the calls that must be approved before a person is asked.
 */
public class ToolCallApproverBeanTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, PersonalAssistant.class, BankTools.class, SmallTransferApprover.class,
                            ToolCallingChatModel.class, ToolCallingChatModel.ModelSupplier.class));

    @RegisterAiService(chatLanguageModelSupplier = ToolCallingChatModel.ModelSupplier.class, tools = BankTools.class)
    @ApplicationScoped
    public interface Assistant {

        Result<String> chat(@MemoryId String memoryId, @UserMessage String message);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @RegisterAiService(chatLanguageModelSupplier = ToolCallingChatModel.ModelSupplier.class, tools = BankTools.class, toolCallApproverSupplier = RegisterAiService.NoToolCallApproverSupplier.class)
    @ApplicationScoped
    public interface PersonalAssistant {

        Result<String> chat(@MemoryId String memoryId, @UserMessage String message);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    /**
     * Approves transfers up to 100 EUR in the place of a person.
     */
    @ApplicationScoped
    public static class SmallTransferApprover implements ToolCallApprover {

        @Override
        public ToolCallApproverResult decide(ToolCallApproverRequest request) {
            List<ToolCallApproverDecision> decisions = new ArrayList<>();
            for (PendingToolCall call : request.pendingToolCalls()) {
                if (((Number) call.toolArgumentsAsMap().get("amount")).intValue() <= 100) {
                    decisions.add(ToolCallApproverDecision.approve());
                } else {
                    decisions.add(ToolCallApproverDecision.escalate());
                }
            }
            return ToolCallApproverResult.from(decisions);
        }
    }

    @Inject
    Assistant assistant;

    @Inject
    PersonalAssistant personalAssistant;

    @BeforeEach
    void reset() {
        BankTools.CALLS.clear();
    }

    @Test
    @ActivateRequestContext
    void aCallTheApproverBeanApprovesRunsWithoutAPerson() {
        Result<String> result = assistant.chat("approver", "Send 50 EUR to Bob");

        assertThat(result.toolApprovalRequest()).isNull();
        assertThat(BankTools.CALLS).containsExactly("getBalance", "transferMoney");
        assertThat(result.content()).isEqualTo("[getBalance: 1250 EUR][transferMoney: Transferred 50 EUR to Bob]");
    }

    @Test
    @ActivateRequestContext
    void anAiServiceCanOptOutOfTheApproverBean() {
        Result<String> suspended = personalAssistant.chat("no-approver", "Send 50 EUR to Bob");

        assertThat(BankTools.CALLS).isEmpty();
        assertThat(suspended.toolApprovalRequest().pendingToolCalls()).hasSize(1);
    }
}
