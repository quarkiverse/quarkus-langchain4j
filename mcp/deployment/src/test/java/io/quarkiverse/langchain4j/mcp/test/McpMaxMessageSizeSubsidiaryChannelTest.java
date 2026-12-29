package io.quarkiverse.langchain4j.mcp.test;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;

import org.awaitility.Awaitility;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.mcp.client.logging.McpLogMessage;
import io.quarkiverse.langchain4j.mcp.runtime.McpClientName;
import io.quarkus.test.QuarkusUnitTest;

/**
 * Verifies that {@code quarkus.langchain4j.mcp.<client>.max-message-size} also applies to the subsidiary SSE channel
 * of the streamable HTTP transport: when the server sends a larger event, the transport closes the stream, so that
 * nothing that follows on it is delivered, and opens the channel again.
 */
public class McpMaxMessageSizeSubsidiaryChannelTest {

    @RegisterExtension
    static QuarkusUnitTest unitTest = new QuarkusUnitTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(MaxMessageSizeMockMcpServer.class)
                    .addAsResource(new StringAsset("""
                            quarkus.langchain4j.openai.api-key=whatever
                            quarkus.langchain4j.mcp.client1.transport-type=streamable-http
                            quarkus.langchain4j.mcp.client1.protocol-version=2025-11-25
                            quarkus.langchain4j.mcp.client1.url=http://localhost:8081/max-message-size-mcp/mcp
                            quarkus.langchain4j.mcp.client1.subsidiary-channel=true
                            quarkus.langchain4j.mcp.client1.max-message-size=4096
                            quarkus.langchain4j.mcp.client1.tool-execution-timeout=5s
                            quarkus.log.category."io.quarkiverse".level=DEBUG
                            """),
                            "application.properties"));

    private static final List<String> RECEIVED_LOG_MESSAGES = new CopyOnWriteArrayList<>();

    @Inject
    @McpClientName("client1")
    McpClient mcpClient;

    public void onLogMessage(@Observes @McpClientName("client1") McpLogMessage logMessage) {
        RECEIVED_LOG_MESSAGES.add(logMessage.data().asText());
    }

    @Test
    public void oversizedEventClosesTheChannelWhichThenReconnects() {
        // initializes the client, which opens the subsidiary channel
        mcpClient.checkHealth();

        Awaitility.await().atMost(10, TimeUnit.SECONDS).until(new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return RECEIVED_LOG_MESSAGES.contains(MaxMessageSizeMockMcpServer.AFTER_RECONNECT);
            }
        });
        assertThat(MaxMessageSizeMockMcpServer.subsidiaryChannelsOpened()).isEqualTo(2);
        assertThat(RECEIVED_LOG_MESSAGES).doesNotContain(MaxMessageSizeMockMcpServer.AFTER_OVERSIZED_EVENT);
    }
}
