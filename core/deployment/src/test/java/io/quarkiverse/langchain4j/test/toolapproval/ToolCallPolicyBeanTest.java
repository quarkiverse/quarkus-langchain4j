package io.quarkiverse.langchain4j.test.toolapproval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.policy.RequestedToolCall;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import dev.langchain4j.service.tool.policy.ToolCallPolicy;
import dev.langchain4j.service.tool.policy.ToolCallPolicyDecision;
import dev.langchain4j.service.tool.policy.ToolCallPolicyRequest;
import dev.langchain4j.service.tool.policy.ToolCallPolicyResult;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A {@link ToolCallPolicy} bean decides about the calls of tools that are not marked.
 */
public class ToolCallPolicyBeanTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, UnmarkedBankTools.class, BankPolicy.class, ToolCallingChatModel.class,
                            ToolCallingChatModel.ModelSupplier.class));

    @RegisterAiService(chatLanguageModelSupplier = ToolCallingChatModel.ModelSupplier.class, tools = UnmarkedBankTools.class)
    @ApplicationScoped
    public interface Assistant {

        Result<String> chat(@MemoryId String memoryId, @UserMessage String message);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @ApplicationScoped
    public static class UnmarkedBankTools {

        static final List<String> CALLS = new CopyOnWriteArrayList<>();

        @Tool("Returns the balance of the account")
        public String getBalance() {
            CALLS.add("getBalance");
            return "1250 EUR";
        }

        @Tool("Transfers money to another account")
        public String transferMoney(String recipient, int amount) {
            CALLS.add("transferMoney");
            return "Transferred " + amount + " EUR to " + recipient;
        }
    }

    /**
     * Requires approval for transfers, and denies the balance.
     */
    @ApplicationScoped
    public static class BankPolicy implements ToolCallPolicy {

        @Override
        public ToolCallPolicyResult decide(ToolCallPolicyRequest request) {
            List<ToolCallPolicyDecision> decisions = new ArrayList<>();
            for (RequestedToolCall call : request.toolCalls()) {
                if (call.toolName().equals("transferMoney")) {
                    decisions.add(ToolCallPolicyDecision.requireApproval("Money leaves the account"));
                } else {
                    decisions.add(ToolCallPolicyDecision.deny("No balance for you"));
                }
            }
            return ToolCallPolicyResult.from(decisions);
        }
    }

    @Inject
    Assistant assistant;

    @BeforeEach
    void reset() {
        UnmarkedBankTools.CALLS.clear();
    }

    @Test
    @ActivateRequestContext
    void policyRequiresApprovalAndDenies() {
        Result<String> suspended = assistant.chat("policy", "Send 50 EUR to Bob");

        assertThat(UnmarkedBankTools.CALLS).isEmpty();
        assertThat(suspended.toolApprovalRequest().pendingToolCalls()).hasSize(1);
        assertThat(suspended.toolApprovalRequest().pendingToolCalls().get(0).approvalRequiredReason())
                .isEqualTo("Money leaves the account");

        Result<String> resumed = assistant.resume("policy", suspended.toolApprovalRequest().approveAll());

        assertThat(UnmarkedBankTools.CALLS).containsExactly("transferMoney");
        assertThat(resumed.content())
                .isEqualTo("[getBalance: No balance for you][transferMoney: Transferred 50 EUR to Bob]");
    }
}
