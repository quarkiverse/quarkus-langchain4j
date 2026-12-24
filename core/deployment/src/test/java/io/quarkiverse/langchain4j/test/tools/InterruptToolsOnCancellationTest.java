package io.quarkiverse.langchain4j.test.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.TimeUnit;

import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import io.quarkiverse.langchain4j.test.tools.CancelRunningToolTest.MyAiService;
import io.quarkiverse.langchain4j.test.tools.CancelRunningToolTest.MyMemoryProviderSupplier;
import io.quarkiverse.langchain4j.test.tools.CancelRunningToolTest.MyTools;
import io.quarkus.test.QuarkusExtensionTest;

public class InterruptToolsOnCancellationTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .withApplicationRoot(CancelRunningToolTest.APPLICATION)
            .overrideRuntimeConfigKey("quarkus.langchain4j.ai-service.interrupt-tools-on-cancellation", "true");

    @Inject
    MyAiService aiService;

    @BeforeEach
    void reset() {
        MyTools.reset();
        MyMemoryProviderSupplier.memory = MessageWindowChatMemory.withMaxMessages(10);
    }

    @ParameterizedTest
    @ValueSource(strings = { "blockingTool", "virtualThreadTool" })
    @ActivateRequestContext
    void runningToolIsInterrupted(String tool) throws InterruptedException {
        CancelRunningToolTest.cancelWhileRunning(aiService, tool);

        assertThat(MyTools.interrupted.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(CancelRunningToolTest.toolResult()).isEqualTo("Tool execution was cancelled");
    }
}
