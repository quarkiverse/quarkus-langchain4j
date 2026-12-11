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
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.ToolBox;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * An AI service can inherit the method that suspends and the method that resumes: the resumed invocation continues
 * the inherited method, with the tools of its {@code @ToolBox}.
 */
public class InheritedAiServiceMethodsToolApprovalTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(BaseAssistant.class, Assistant.class, BankTools.class, ToolCallingChatModel.class,
                            ToolCallingChatModel.ModelSupplier.class));

    // without @UserMessage, which would make an AI service of this interface too
    public interface BaseAssistant {

        @ToolBox(BankTools.class)
        Result<String> chat(@MemoryId String memoryId, String message);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @RegisterAiService(chatLanguageModelSupplier = ToolCallingChatModel.ModelSupplier.class)
    @ApplicationScoped
    public interface Assistant extends BaseAssistant {
    }

    @Inject
    Assistant assistant;

    @BeforeEach
    void reset() {
        BankTools.CALLS.clear();
    }

    @Test
    @ActivateRequestContext
    void suspendsAndResumesWithInheritedMethods() {
        Result<String> suspended = assistant.chat("inherited", "Send 50 EUR to Bob");
        assertThat(suspended.toolApprovalRequest()).isNotNull();
        assertThat(BankTools.CALLS).isEmpty();

        Result<String> resumed = assistant.resume("inherited", suspended.toolApprovalRequest().approveAll());

        assertThat(BankTools.CALLS).containsExactly("getBalance", "transferMoney");
        assertThat(resumed.content()).isEqualTo("[getBalance: 1250 EUR][transferMoney: Transferred 50 EUR to Bob]");
    }
}
