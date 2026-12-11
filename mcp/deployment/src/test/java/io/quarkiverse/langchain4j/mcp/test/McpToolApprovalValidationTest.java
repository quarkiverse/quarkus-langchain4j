package io.quarkiverse.langchain4j.mcp.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.util.function.Consumer;

import jakarta.enterprise.context.ApplicationScoped;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.mcp.runtime.McpToolBox;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * An AI service method that gets the tools of an MCP client whose tools require approval must be able to return a
 * suspended invocation. The clients and what they require are fixed when the application is built, so the build fails.
 */
public class McpToolApprovalValidationTest {

    @RegisterExtension
    static QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, McpToolApprovalTest.BankChatModel.class,
                            McpToolApprovalTest.BankChatModelSupplier.class))
            .overrideConfigKey("quarkus.langchain4j.openai.api-key", "whatever")
            .overrideConfigKey("quarkus.langchain4j.mcp.bank.transport-type", "streamable-http")
            .overrideConfigKey("quarkus.langchain4j.mcp.bank.url", "http://localhost:1/mcp")
            .overrideConfigKey("quarkus.langchain4j.mcp.bank.require-approval", "always")
            .assertException(new Consumer<Throwable>() {
                @Override
                public void accept(Throwable t) {
                    assertThat(t).hasMessageContaining(Assistant.class.getName() + "#chat")
                            .hasMessageContaining("the tools of the MCP client 'bank'")
                            .hasMessageContaining("quarkus.langchain4j.mcp.bank.require-approval=always")
                            .hasMessageContaining("Return Result<T>, TokenStream, or Multi<ChatEvent>");
                }
            });

    @Test
    void buildShouldHaveFailed() {
        fail("Should not be called");
    }

    @RegisterAiService(chatLanguageModelSupplier = McpToolApprovalTest.BankChatModelSupplier.class)
    @ApplicationScoped
    public interface Assistant {

        @McpToolBox("bank")
        String chat(@MemoryId String memoryId, @UserMessage String message);
    }
}
