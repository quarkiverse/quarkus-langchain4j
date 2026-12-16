package io.quarkiverse.langchain4j.mcp.test;

import static io.quarkiverse.langchain4j.mcp.test.McpServerHelper.copyMcpServerScriptToSrcTestResourcesIfItsNotThereAlready;
import static io.quarkiverse.langchain4j.mcp.test.McpServerHelper.skipTestsIfJbangNotAvailable;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;

import org.awaitility.core.ThrowingRunnable;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.mcp.client.McpClient;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.quarkiverse.langchain4j.mcp.runtime.McpClientName;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Verifies that disabling the OpenTelemetry SDK at run time turns off the tracing of the MCP client,
 * even though MCP tracing itself is left enabled.
 */
public class McpTracingSdkDisabledTest {

    @RegisterExtension
    static QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(new Supplier<JavaArchive>() {
                @Override
                public JavaArchive get() {
                    return ShrinkWrap.create(JavaArchive.class)
                            .addClasses(McpServerHelper.class, InMemorySpanExporterProducer.class);
                }
            })
            .overrideConfigKey("quarkus.langchain4j.mcp.client1.transport-type", "stdio")
            .overrideConfigKey("quarkus.langchain4j.mcp.client1.protocol-version", "2025-11-25")
            .overrideConfigKey("quarkus.langchain4j.mcp.client1.command",
                    "jbang,--quiet,--fresh,run,src/test/resources/tracing_mcp_server.java")
            .overrideConfigKey("quarkus.langchain4j.mcp.client1.tool-execution-timeout", "3s")
            .overrideConfigKey("quarkus.otel.sdk.disabled", "true");

    @Inject
    @McpClientName("client1")
    McpClient mcpClient;

    @Inject
    InMemorySpanExporter spanExporter;

    @BeforeAll
    static void setup() throws Exception {
        copyMcpServerScriptToSrcTestResourcesIfItsNotThereAlready("tracing_mcp_server.java");
        skipTestsIfJbangNotAvailable();
    }

    @Test
    public void noMcpSpansAndNoTraceContextPropagation() {
        ToolExecutionRequest request = ToolExecutionRequest.builder()
                .name("echoMeta")
                .arguments("{\"key\": \"traceparent\"}")
                .build();
        String result = mcpClient.executeTool(request).resultText();

        // the server did not receive any trace context
        assertThat(result).isEqualTo("null");
        await().during(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(300))
                .untilAsserted(new ThrowingRunnable() {
                    @Override
                    public void run() {
                        assertThat(spanExporter.getFinishedSpanItems()).isEmpty();
                    }
                });
    }

    @ApplicationScoped
    public static class InMemorySpanExporterProducer {
        @Produces
        @ApplicationScoped
        InMemorySpanExporter exporter() {
            return InMemorySpanExporter.create();
        }
    }
}
