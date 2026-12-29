package io.quarkiverse.langchain4j.mcp.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import jakarta.inject.Inject;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.mcp.client.McpClient;
import io.quarkiverse.langchain4j.mcp.runtime.McpClientName;
import io.quarkiverse.langchain4j.mcp.test.mock.McpMockServer;
import io.quarkiverse.langchain4j.mcp.test.mock.McpTool;
import io.quarkiverse.langchain4j.testing.internal.WiremockAware;

/**
 * Verifies that {@code quarkus.langchain4j.mcp.<client>.max-message-size} limits the size of a single message that
 * the streamable HTTP transport accepts from the server, for both a JSON response and an event of an SSE response:
 * a request whose response is larger fails, and the client keeps working afterwards.
 * Subclasses choose the protocol version spoken by the client and the server, and configure the limit as
 * {@link #MAX_MESSAGE_SIZE}.
 */
public abstract class AbstractMcpMaxMessageSizeTest extends WiremockAware {

    /**
     * The limit that subclasses configure, in bytes. It leaves enough room for the messages of the handshake.
     */
    protected static final int MAX_MESSAGE_SIZE = 4096;

    private static final String SMALL_RESULT = "The sum of 5 and 12 is 17.";
    private static final String LARGE_RESULT = "x".repeat(2 * MAX_MESSAGE_SIZE);

    @Inject
    @McpClientName("client1")
    McpClient mcpClient;

    protected abstract McpMockServer<?> mcpServer();

    @BeforeEach
    void setUpMcpServer() {
        mcpServer()
                .reset()
                .stubInitialization()
                .stubTools(McpTool.ADD)
                .stubToolCall("add", "{\"format\": \"json\", \"size\": \"small\"}", SMALL_RESULT)
                .stubToolCall("add", "{\"format\": \"json\", \"size\": \"large\"}", LARGE_RESULT)
                .responseFormat(McpMockServer.ResponseFormat.SSE)
                .stubToolCall("add", "{\"format\": \"sse\", \"size\": \"small\"}", SMALL_RESULT)
                .stubToolCall("add", "{\"format\": \"sse\", \"size\": \"large\"}", LARGE_RESULT);
    }

    @Test
    public void jsonResponseWithinTheLimitIsAccepted() {
        assertThat(callTool("json", "small")).isEqualTo(SMALL_RESULT);
    }

    @Test
    public void jsonResponseOverTheLimitFailsTheRequest() {
        assertRejectedAsTooLarge("json");
        // the client is still usable
        assertThat(callTool("json", "small")).isEqualTo(SMALL_RESULT);
    }

    @Test
    public void sseEventWithinTheLimitIsAccepted() {
        assertThat(callTool("sse", "small")).isEqualTo(SMALL_RESULT);
    }

    @Test
    public void sseEventOverTheLimitFailsTheRequest() {
        assertRejectedAsTooLarge("sse");
        // the client is still usable
        assertThat(callTool("sse", "small")).isEqualTo(SMALL_RESULT);
    }

    private void assertRejectedAsTooLarge(String format) {
        Throwable failure = catchThrowable(new ThrowingCallable() {
            @Override
            public void call() {
                callTool(format, "large");
            }
        });
        assertThat(failure).isNotNull();
        assertThat(failure).hasStackTraceContaining(
                "Message from the MCP server exceeds the maximum size of " + MAX_MESSAGE_SIZE + " bytes");
    }

    private String callTool(String format, String size) {
        return mcpClient.executeTool(ToolExecutionRequest.builder()
                .name("add")
                .arguments("{\"format\": \"" + format + "\", \"size\": \"" + size + "\"}")
                .build()).resultText();
    }
}
