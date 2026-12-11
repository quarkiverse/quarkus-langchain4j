package io.quarkiverse.langchain4j.test.toolapproval;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.invocation.InvocationParameters;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.ToolBox;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Overloaded methods differ by their parameters only: a resumed invocation continues the overload that suspended,
 * with its tools, and not another method with the same name and return type.
 */
public class OverloadedMethodsToolApprovalTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, BankTools.class, ToolCallingChatModel.class,
                            ToolCallingChatModel.ModelSupplier.class));

    @RegisterAiService(chatLanguageModelSupplier = ToolCallingChatModel.ModelSupplier.class)
    @ApplicationScoped
    public interface Assistant {

        Result<String> chat(@MemoryId String memoryId, @UserMessage String message);

        @ToolBox(BankTools.class)
        Result<String> chat(@MemoryId String memoryId, @UserMessage String message, InvocationParameters parameters);

        Result<String> chat(@MemoryId String memoryId, @UserMessage String message, int unused);

        Result<String> chat(@MemoryId String memoryId, @UserMessage String message, long unused);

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
    void resumesTheOverloadThatSuspended() {
        Result<String> suspended = assistant.chat("overloaded", "Send 50 EUR to Bob", new InvocationParameters());
        assertThat(suspended.toolApprovalRequest()).isNotNull();

        Result<String> resumed = assistant.resume("overloaded", suspended.toolApprovalRequest().approveAll());

        assertThat(BankTools.CALLS).containsExactly("getBalance", "transferMoney");
        assertThat(resumed.content()).isEqualTo("[getBalance: 1250 EUR][transferMoney: Transferred 50 EUR to Bob]");
    }
}
