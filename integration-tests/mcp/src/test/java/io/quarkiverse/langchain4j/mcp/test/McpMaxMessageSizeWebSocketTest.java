package io.quarkiverse.langchain4j.mcp.test;

import static io.quarkiverse.langchain4j.mcp.test.McpServerHelper.skipTestsIfJbangNotAvailable;
import static io.quarkiverse.langchain4j.mcp.test.McpServerHelper.startServerHttp;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import jakarta.inject.Inject;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.mcp.client.McpClient;
import io.quarkiverse.langchain4j.mcp.runtime.McpClientName;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Verifies that {@code quarkus.langchain4j.mcp.<client>.max-message-size} limits the size of a single message that
 * the WebSocket transport accepts from the server: a request whose response is larger fails.
 */
class McpMaxMessageSizeWebSocketTest {

    /**
     * Large enough for the handshake and the tool list of the server, in bytes.
     */
    private static final int MAX_MESSAGE_SIZE = 32 * 1024;

    private static Process process;

    @RegisterExtension
    static QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(McpServerHelper.class))
            .overrideConfigKey("quarkus.langchain4j.mcp.client1.transport-type", "websocket")
            .overrideConfigKey("quarkus.langchain4j.mcp.client1.url", "ws://localhost:8182/mcp/ws")
            .overrideConfigKey("quarkus.langchain4j.mcp.client1.max-message-size", "32K")
            .overrideConfigKey("quarkus.langchain4j.mcp.client1.tool-execution-timeout", "5s")
            .overrideConfigKey("quarkus.log.category.\"io.quarkiverse\".level", "DEBUG");

    @Inject
    @McpClientName("client1")
    McpClient mcpClient;

    @BeforeAll
    static void setup() throws Exception {
        skipTestsIfJbangNotAvailable();
        process = startServerHttp("tools_mcp_server.java", 8182);
    }

    @AfterAll
    static void teardown() throws Exception {
        if (process != null && process.isAlive()) {
            McpServerHelper.destroyProcessTree(process);
        }
    }

    @Test
    void messageWithinTheLimitIsAccepted() {
        String input = "x".repeat(MAX_MESSAGE_SIZE / 2);

        assertThat(echo(input)).isEqualTo(input);
    }

    @Test
    void messageOverTheLimitFailsTheRequest() {
        String input = "x".repeat(2 * MAX_MESSAGE_SIZE);

        Throwable failure = catchThrowable(new ThrowingCallable() {
            @Override
            public void call() {
                echo(input);
            }
        });

        assertThat(failure).isNotNull();
        assertThat(failure).hasStackTraceContaining(
                "Message from the MCP server exceeds the maximum size of " + MAX_MESSAGE_SIZE + " bytes");
    }

    private String echo(String input) {
        return mcpClient.executeTool(ToolExecutionRequest.builder()
                .name("echoString")
                .arguments("{\"input\": \"" + input + "\"}")
                .build()).resultText();
    }
}
