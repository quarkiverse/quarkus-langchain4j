package io.quarkiverse.langchain4j.test.toolapproval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.util.function.Consumer;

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
 * A request scoped AI service clears its chat memory when the request ends, so an invocation it suspends could not be
 * resumed in a later request: the build fails for such an AI service that can call a tool that requires approval.
 */
public class RequestScopedAiServiceWithToolApprovalTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, BankTools.class, ToolCallingChatModel.class,
                            ToolCallingChatModel.ModelSupplier.class))
            .assertException(new Consumer<Throwable>() {
                @Override
                public void accept(Throwable failure) {
                    assertThat(failure).hasMessageContaining("Assistant' can call the tool 'transferMoney'")
                            .hasMessageContaining("it is request scoped (the default")
                            .hasMessageContaining("@ApplicationScoped or @SessionScoped");
                }
            });

    @RegisterAiService(chatLanguageModelSupplier = ToolCallingChatModel.ModelSupplier.class, tools = BankTools.class)
    public interface Assistant {

        Result<String> chat(@MemoryId String memoryId, @UserMessage String message);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @Test
    void buildFails() {
        fail("The build must fail");
    }
}
