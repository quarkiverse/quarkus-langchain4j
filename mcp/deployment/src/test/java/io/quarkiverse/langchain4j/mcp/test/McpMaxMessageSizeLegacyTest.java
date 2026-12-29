package io.quarkiverse.langchain4j.mcp.test;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.langchain4j.mcp.test.mock.LegacyMcpMockServer;
import io.quarkiverse.langchain4j.mcp.test.mock.McpMockServer;
import io.quarkus.test.QuarkusExtensionTest;

public class McpMaxMessageSizeLegacyTest extends AbstractMcpMaxMessageSizeTest {

    private static final String MCP_PATH = "/mcp/max-message-size-legacy";

    @RegisterExtension
    static QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(AbstractMcpMaxMessageSizeTest.class)
                    .addPackage(McpMockServer.class.getPackage())
                    .addAsResource(new StringAsset("""
                            quarkus.langchain4j.openai.api-key=whatever
                            quarkus.langchain4j.mcp.client1.transport-type=streamable-http
                            quarkus.langchain4j.mcp.client1.protocol-version=%s
                            quarkus.langchain4j.mcp.client1.url=%s
                            quarkus.langchain4j.mcp.client1.max-message-size=%d
                            quarkus.langchain4j.mcp.client1.log-requests=true
                            quarkus.langchain4j.mcp.client1.tool-execution-timeout=5s
                            quarkus.log.category."dev.langchain4j".level=DEBUG
                            quarkus.log.category."io.quarkiverse".level=DEBUG
                            """.formatted(LegacyMcpMockServer.PROTOCOL_VERSION, wiremockUrlForConfig(MCP_PATH),
                            MAX_MESSAGE_SIZE)),
                            "application.properties"));

    @Override
    protected McpMockServer<?> mcpServer() {
        return McpMockServer.legacy(wiremock(), MCP_PATH);
    }
}
