package io.quarkiverse.langchain4j.mcp.test;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.github.tomakehurst.wiremock.matching.RequestPatternBuilder;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.mcp.McpToolCallPolicy;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.policy.ToolApprovalRequest;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import dev.langchain4j.service.tool.policy.ToolCallPolicy;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.mcp.runtime.McpToolBox;
import io.quarkiverse.langchain4j.mcp.test.mock.McpMockServer;
import io.quarkiverse.langchain4j.mcp.test.mock.McpTool;
import io.quarkiverse.langchain4j.mcp.test.mock.ModernMcpMockServer;
import io.quarkiverse.langchain4j.testing.internal.WiremockAware;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * {@code quarkus.langchain4j.mcp.<client>.trust-tool-hints} says whether the hints of an MCP server about its tools
 * are trusted. Under {@link McpToolCallPolicy#requireApprovalForSideEffects()}, a call of a read-only tool runs
 * without approval only when its client trusts the hints.
 */
public class McpTrustToolHintsTest extends WiremockAware {

    private static final String BANK_PATH = "/mcp/trust-tool-hints/bank";
    private static final String SHOP_PATH = "/mcp/trust-tool-hints/shop";

    // language=JSON
    private static final McpTool GET_BALANCE = new McpTool("get_balance", """
            {
              "name": "get_balance",
              "description": "Returns the balance of the account",
              "inputSchema": { "type": "object", "properties": {} },
              "annotations": { "readOnlyHint": true }
            }
            """);

    // language=JSON
    private static final McpTool GET_PRICE = new McpTool("get_price", """
            {
              "name": "get_price",
              "description": "Returns the price of the product",
              "inputSchema": { "type": "object", "properties": {} },
              "annotations": { "readOnlyHint": true }
            }
            """);

    @RegisterExtension
    static QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, ToolCallingChatModel.class, ToolCallingChatModelSupplier.class,
                            SideEffectsPolicySupplier.class)
                    .addPackage(McpMockServer.class.getPackage()))
            .overrideConfigKey("quarkus.langchain4j.mcp.bank.transport-type", "streamable-http")
            .overrideConfigKey("quarkus.langchain4j.mcp.shop.transport-type", "streamable-http")
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.api-key", "whatever")
            .overrideRuntimeConfigKey("quarkus.langchain4j.mcp.bank.protocol-version", ModernMcpMockServer.PROTOCOL_VERSION)
            .overrideRuntimeConfigKey("quarkus.langchain4j.mcp.bank.url", wiremockUrlForConfig(BANK_PATH))
            .overrideRuntimeConfigKey("quarkus.langchain4j.mcp.bank.trust-tool-hints", "true")
            // the shop does not set trust-tool-hints: the hints of its server are not trusted
            .overrideRuntimeConfigKey("quarkus.langchain4j.mcp.shop.protocol-version", ModernMcpMockServer.PROTOCOL_VERSION)
            .overrideRuntimeConfigKey("quarkus.langchain4j.mcp.shop.url", wiremockUrlForConfig(SHOP_PATH));

    @RegisterAiService(chatLanguageModelSupplier = ToolCallingChatModelSupplier.class, toolCallPolicySupplier = SideEffectsPolicySupplier.class)
    @ApplicationScoped
    public interface Assistant {

        @McpToolBox("bank")
        Result<String> bank(@MemoryId String memoryId, @UserMessage String toolName);

        @McpToolBox("shop")
        Result<String> shop(@MemoryId String memoryId, @UserMessage String toolName);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @Inject
    Assistant assistant;

    @BeforeEach
    void setUp() {
        McpMockServer.modern(wiremock(), BANK_PATH).reset()
                .stubInitialization()
                .stubTools(GET_BALANCE)
                .stubToolCall("get_balance", "{}", "1250 EUR");
        McpMockServer.modern(wiremock(), SHOP_PATH)
                .stubInitialization()
                .stubTools(GET_PRICE)
                .stubToolCall("get_price", "{}", "20 EUR");
        resetRequests();
    }

    @Test
    @ActivateRequestContext
    void readOnlyToolOfATrustedServerRunsWithoutApproval() {
        Result<String> result = assistant.bank("trusted", "get_balance");

        assertThat(result.toolApprovalRequest()).isNull();
        assertThat(result.content()).isEqualTo("[get_balance: 1250 EUR]");
        wiremock().verifyThat(1, toolCallOf(BANK_PATH, "get_balance"));
    }

    @Test
    @ActivateRequestContext
    void readOnlyToolOfAnUntrustedServerNeedsApproval() {
        Result<String> suspended = assistant.shop("untrusted", "get_price");

        ToolApprovalRequest request = suspended.toolApprovalRequest();
        assertThat(request).isNotNull();
        assertThat(request.pendingToolCalls()).hasSize(1);
        assertThat(request.pendingToolCalls().get(0).toolExecutionRequest().name()).isEqualTo("get_price");
        assertThat(request.pendingToolCalls().get(0).approvalRequiredReason()).contains("not trusted");
        wiremock().verifyThat(0, toolCallOf(SHOP_PATH, "get_price"));

        Result<String> resumed = assistant.resume("untrusted", request.approveAll());

        assertThat(resumed.content()).isEqualTo("[get_price: 20 EUR]");
        wiremock().verifyThat(1, toolCallOf(SHOP_PATH, "get_price"));
    }

    private static RequestPatternBuilder toolCallOf(String path, String toolName) {
        return postRequestedFor(urlPathEqualTo(path))
                .withRequestBody(matchingJsonPath("$.method", equalTo("tools/call")))
                .withRequestBody(matchingJsonPath("$.params.name", equalTo(toolName)));
    }

    @ApplicationScoped
    public static class SideEffectsPolicySupplier implements Supplier<ToolCallPolicy> {

        @Override
        public ToolCallPolicy get() {
            return McpToolCallPolicy.requireApprovalForSideEffects();
        }
    }

    /**
     * Calls the tool that the user message names, and answers with its result once it has it.
     */
    public static class ToolCallingChatModel implements ChatModel {

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            List<ChatMessage> messages = chatRequest.messages();
            ChatMessage last = messages.get(messages.size() - 1);
            if (last instanceof ToolExecutionResultMessage result) {
                return ChatResponse.builder()
                        .aiMessage(AiMessage.from("[" + result.toolName() + ": " + result.text() + "]"))
                        .build();
            }
            String toolName = ((dev.langchain4j.data.message.UserMessage) last).singleText();
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from(
                            ToolExecutionRequest.builder().id("1").name(toolName).arguments("{}").build()))
                    .build();
        }
    }

    public static class ToolCallingChatModelSupplier implements Supplier<ChatModel> {

        @Override
        public ChatModel get() {
            return new ToolCallingChatModel();
        }
    }
}
