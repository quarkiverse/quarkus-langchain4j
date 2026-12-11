package io.quarkiverse.langchain4j.test.toolapproval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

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
import dev.langchain4j.service.tool.policy.ToolApprovalRequest;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import dev.langchain4j.service.tool.policy.ToolApprovalStateException;
import dev.langchain4j.service.tool.policy.ToolCallWithStatus;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * An AI service with a tool marked with {@code @Tool(requiresApproval = true)} suspends instead of running the calls of
 * the response, and runs them as decided when it is resumed.
 */
public class ToolRequiringApprovalTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, BankTools.class, ToolCallingChatModel.class,
                            ToolCallingChatModel.ModelSupplier.class));

    @RegisterAiService(chatLanguageModelSupplier = ToolCallingChatModel.ModelSupplier.class, tools = BankTools.class)
    @ApplicationScoped
    public interface Assistant {

        Result<String> chat(@MemoryId String memoryId, @UserMessage String message);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @Inject
    Assistant assistant;

    @BeforeEach
    void reset() {
        BankTools.CALLS.clear();
    }

    @Test
    @ActivateRequestContext
    void suspendsBeforeAnyCallOfTheResponseRuns() {
        Result<String> suspended = assistant.chat("suspends", "Send 50 EUR to Bob");

        assertThat(BankTools.CALLS).isEmpty();
        assertThat(suspended.content()).isNull();
        ToolApprovalRequest request = suspended.toolApprovalRequest();
        assertThat(request).isNotNull();
        assertThat(request.toolCalls()).hasSize(2);
        assertThat(request.toolCalls().get(0).status()).isEqualTo(ToolCallWithStatus.Status.ALLOWED);
        assertThat(request.pendingToolCalls()).hasSize(1);
        assertThat(request.pendingToolCalls().get(0).toolExecutionRequest().name()).isEqualTo("transferMoney");
    }

    @Test
    @ActivateRequestContext
    void approvedCallsRunWhenResumed() {
        Result<String> suspended = assistant.chat("approves", "Send 50 EUR to Bob");

        Result<String> resumed = assistant.resume("approves", suspended.toolApprovalRequest().approveAll());

        assertThat(resumed.toolApprovalRequest()).isNull();
        assertThat(BankTools.CALLS).containsExactly("getBalance", "transferMoney");
        assertThat(resumed.content()).isEqualTo("[getBalance: 1250 EUR][transferMoney: Transferred 50 EUR to Bob]");
    }

    @Test
    @ActivateRequestContext
    void rejectedCallsDoNotRun() {
        Result<String> suspended = assistant.chat("rejects", "Send 50 EUR to Bob");

        Result<String> resumed = assistant.resume("rejects",
                suspended.toolApprovalRequest().rejectAll("The user did not approve this transfer."));

        assertThat(BankTools.CALLS).containsExactly("getBalance");
        assertThat(resumed.content())
                .isEqualTo("[getBalance: 1250 EUR][transferMoney: The user did not approve this transfer.]");
    }

    @Test
    @ActivateRequestContext
    void suspensionSurvivesTheRequestAsJson() {
        Result<String> suspended = assistant.chat("json", "Send 50 EUR to Bob");
        String json = suspended.toolApprovalRequest().toJson();

        Result<String> resumed = assistant.resume("json", ToolApprovalRequest.fromJson(json).approveAll());

        assertThat(BankTools.CALLS).containsExactly("getBalance", "transferMoney");
        assertThat(resumed.toolApprovalRequest()).isNull();
    }

    @Test
    @ActivateRequestContext
    void aSuspensionIsResumedOnlyOnce() {
        Result<String> suspended = assistant.chat("once", "Send 50 EUR to Bob");
        ToolApprovalResponse response = suspended.toolApprovalRequest().approveAll();
        assistant.resume("once", response);

        try {
            assistant.resume("once", response);
            fail("A second resume must fail");
        } catch (ToolApprovalStateException expected) {
            assertThat(expected.kind()).isEqualTo(ToolApprovalStateException.Kind.NOTHING_TO_RESUME);
            assertThat(BankTools.CALLS).containsExactly("getBalance", "transferMoney");
        }
    }

    @Test
    @ActivateRequestContext
    void aNewMessageWhileSuspendedFails() {
        Result<String> suspended = assistant.chat("new-message", "Send 50 EUR to Bob");

        try {
            assistant.chat("new-message", "Never mind");
            fail("A new message while tool calls wait for approval must fail");
        } catch (ToolApprovalStateException expected) {
            assertThat(expected.kind()).isEqualTo(ToolApprovalStateException.Kind.CALLS_WAIT_FOR_APPROVAL);
            assertThat(expected.toolApprovalRequest()).isEqualTo(suspended.toolApprovalRequest());
        }
        assertThat(BankTools.CALLS).isEmpty();
    }
}
