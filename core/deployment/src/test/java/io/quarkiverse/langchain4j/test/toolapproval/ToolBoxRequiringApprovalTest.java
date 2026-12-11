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

import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.ToolBox;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A resumed invocation continues the method that suspended: it runs the approved calls with the tools of that
 * method's {@code @ToolBox}, which the resume method does not have.
 */
public class ToolBoxRequiringApprovalTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, BankTools.class, ToolCallingChatModel.class,
                            ToolCallingChatModel.ModelSupplier.class));

    @RegisterAiService(chatLanguageModelSupplier = ToolCallingChatModel.ModelSupplier.class)
    @ApplicationScoped
    public interface Assistant {

        @ToolBox(BankTools.class)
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
    void resumesWithTheToolsOfTheMethodThatSuspended() {
        Result<String> suspended = assistant.chat("toolbox", "Send 50 EUR to Bob");
        assertThat(suspended.toolApprovalRequest()).isNotNull();
        assertThat(BankTools.CALLS).isEmpty();

        Result<String> resumed = assistant.resume("toolbox", suspended.toolApprovalRequest().approveAll());

        assertThat(resumed.toolApprovalRequest()).isNull();
        assertThat(BankTools.CALLS).containsExactly("getBalance", "transferMoney");
        assertThat(resumed.content()).isEqualTo("[getBalance: 1250 EUR][transferMoney: Transferred 50 EUR to Bob]");
    }
}
