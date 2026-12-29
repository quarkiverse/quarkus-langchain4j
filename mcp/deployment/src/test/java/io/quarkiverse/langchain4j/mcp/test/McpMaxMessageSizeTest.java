package io.quarkiverse.langchain4j.mcp.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import jakarta.inject.Inject;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.mcp.client.McpClient;
import io.quarkiverse.langchain4j.mcp.runtime.McpClientName;
import io.quarkus.test.QuarkusUnitTest;

/**
 * Verifies that {@code quarkus.langchain4j.mcp.<client>.max-message-size} limits the size of a single message that
 * the streamable HTTP transport accepts from the server, for both a JSON response and an event of an SSE response:
 * a request whose response is larger fails, and the client keeps working afterwards.
 */
public class McpMaxMessageSizeTest {

    private static final int MAX_MESSAGE_SIZE = 4096;

    @RegisterExtension
    static QuarkusUnitTest unitTest = new QuarkusUnitTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(MaxMessageSizeMockMcpServer.class)
                    .addAsResource(new StringAsset("""
                            quarkus.langchain4j.openai.api-key=whatever
                            quarkus.langchain4j.mcp.client1.transport-type=streamable-http
                            quarkus.langchain4j.mcp.client1.protocol-version=2025-11-25
                            quarkus.langchain4j.mcp.client1.url=http://localhost:8081/max-message-size-mcp/mcp
                            quarkus.langchain4j.mcp.client1.max-message-size=%d
                            quarkus.langchain4j.mcp.client1.tool-execution-timeout=5s
                            quarkus.log.category."io.quarkiverse".level=DEBUG
                            """.formatted(MAX_MESSAGE_SIZE)),
                            "application.properties"));

    @Inject
    @McpClientName("client1")
    McpClient mcpClient;

    @Test
    public void jsonResponseWithinTheLimitIsAccepted() {
        assertThat(callTool("json", 1000)).isEqualTo("x".repeat(1000));
    }

    @Test
    public void jsonResponseOverTheLimitFailsTheRequest() {
        assertRejectedAsTooLarge("json");
        // the client is still usable
        assertThat(callTool("json", 1000)).isEqualTo("x".repeat(1000));
    }

    @Test
    public void sseEventWithinTheLimitIsAccepted() {
        assertThat(callTool("sse", 1000)).isEqualTo("x".repeat(1000));
    }

    @Test
    public void sseEventWithEmptyDataIsIgnored() {
        assertThat(callTool("sse-after-ping", 1000)).isEqualTo("x".repeat(1000));
    }

    @Test
    public void sseEventOverTheLimitFailsTheRequest() {
        assertRejectedAsTooLarge("sse");
        // the client is still usable
        assertThat(callTool("sse", 1000)).isEqualTo("x".repeat(1000));
    }

    @Test
    public void errorResponseOverTheLimitFailsTheRequestWithoutItsBody() {
        Throwable failure = catchThrowable(new ThrowingCallable() {
            @Override
            public void call() {
                callTool("error", 2 * MAX_MESSAGE_SIZE);
            }
        });

        assertThat(failure).isNotNull();
        assertThat(failure).hasStackTraceContaining("Unexpected status code: 500");
        assertThat(failure.toString()).doesNotContain("xxxx");
        // the client is still usable
        assertThat(callTool("json", 1000)).isEqualTo("x".repeat(1000));
    }

    private void assertRejectedAsTooLarge(String format) {
        Throwable failure = catchThrowable(new ThrowingCallable() {
            @Override
            public void call() {
                callTool(format, 2 * MAX_MESSAGE_SIZE);
            }
        });
        assertThat(failure).isNotNull();
        assertThat(failure).hasStackTraceContaining(
                "Message from the MCP server exceeds the maximum size of " + MAX_MESSAGE_SIZE + " bytes");
    }

    private String callTool(String format, int size) {
        return mcpClient.executeTool(ToolExecutionRequest.builder()
                .name("echo")
                .arguments("{\"format\": \"" + format + "\", \"size\": " + size + "}")
                .build()).resultText();
    }
}
