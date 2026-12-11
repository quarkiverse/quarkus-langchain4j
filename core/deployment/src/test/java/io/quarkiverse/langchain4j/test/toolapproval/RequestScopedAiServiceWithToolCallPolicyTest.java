package io.quarkiverse.langchain4j.test.toolapproval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A tool call policy is only known when the application runs, so what the build checks for the tools that require
 * approval is checked when the AI service is created: a request scoped AI service, which clears its chat memory when
 * the request ends, cannot have a policy that can require approval.
 */
public class RequestScopedAiServiceWithToolCallPolicyTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, ToolCallPolicyBeanTest.UnmarkedBankTools.class,
                            ToolCallPolicyBeanTest.BankPolicy.class, ToolCallingChatModel.class,
                            ToolCallingChatModel.ModelSupplier.class));

    // request scoped, as it has no scope annotation
    @RegisterAiService(chatLanguageModelSupplier = ToolCallingChatModel.ModelSupplier.class, tools = ToolCallPolicyBeanTest.UnmarkedBankTools.class)
    public interface Assistant {

        Result<String> chat(@MemoryId String memoryId, @UserMessage String message);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @Inject
    Assistant assistant;

    @Test
    @ActivateRequestContext
    void theAiServiceCannotBeCreated() {
        try {
            assistant.chat("policy", "Send 50 EUR to Bob");
            fail("A request scoped AI service cannot have a tool call policy that can require approval");
        } catch (RuntimeException expected) {
            assertThat(expected).hasStackTraceContaining("has a tool call policy that can require approval")
                    .hasStackTraceContaining("it is request scoped")
                    .hasStackTraceContaining("@ApplicationScoped or @SessionScoped");
        }
        assertThat(ToolCallPolicyBeanTest.UnmarkedBankTools.CALLS).isEmpty();
    }
}
