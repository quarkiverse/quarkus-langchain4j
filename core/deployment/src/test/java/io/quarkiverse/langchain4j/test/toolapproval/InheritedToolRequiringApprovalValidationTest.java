package io.quarkiverse.langchain4j.test.toolapproval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.util.function.Consumer;

import jakarta.enterprise.context.ApplicationScoped;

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
 * A tool class also has the tools that it inherits: the build fails for a method that can call an inherited tool that
 * requires approval and cannot return a suspended invocation.
 */
public class InheritedToolRequiringApprovalValidationTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, BankTools.class, PremiumBankTools.class, ToolCallingChatModel.class,
                            ToolCallingChatModel.ModelSupplier.class))
            .assertException(new Consumer<Throwable>() {
                @Override
                public void accept(Throwable failure) {
                    assertThat(failure).hasMessageContaining("Assistant#chat")
                            .hasMessageContaining("'transferMoney', which requires approval")
                            .hasMessageContaining("returns java.lang.String");
                }
            });

    /**
     * Declares no tool itself: {@code transferMoney}, which requires approval, comes from {@link BankTools}.
     */
    @ApplicationScoped
    public static class PremiumBankTools extends BankTools {
    }

    @RegisterAiService(chatLanguageModelSupplier = ToolCallingChatModel.ModelSupplier.class, tools = PremiumBankTools.class)
    @ApplicationScoped
    public interface Assistant {

        String chat(@MemoryId String memoryId, @UserMessage String message);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @Test
    void buildFails() {
        fail("The build must fail");
    }
}
