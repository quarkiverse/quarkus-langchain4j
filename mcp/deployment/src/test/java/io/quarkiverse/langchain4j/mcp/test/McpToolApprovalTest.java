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
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.policy.ToolApprovalRequest;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import dev.langchain4j.service.tool.policy.ToolCallWithStatus;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.mcp.runtime.McpToolBox;
import io.quarkiverse.langchain4j.mcp.test.mock.McpMockServer;
import io.quarkiverse.langchain4j.mcp.test.mock.McpTool;
import io.quarkiverse.langchain4j.mcp.test.mock.ModernMcpMockServer;
import io.quarkiverse.langchain4j.testing.internal.WiremockAware;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * With {@code quarkus.langchain4j.mcp.<client>.require-approval=side-effects}, a call of a tool that the MCP server
 * does not mark as free of side effects suspends the invocation: nothing is sent to the server until the call is
 * approved, and a rejected call is never sent.
 */
public class McpToolApprovalTest extends WiremockAware {

    private static final String BANK_PATH = "/mcp/tool-approval/bank";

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
    private static final McpTool TRANSFER_MONEY = new McpTool("transfer_money", """
            {
              "name": "transfer_money",
              "description": "Transfers money to a recipient",
              "inputSchema": {
                "type": "object",
                "properties": {
                  "recipient": { "type": "string" },
                  "amount": { "type": "number" }
                },
                "required": ["recipient", "amount"]
              },
              "annotations": { "readOnlyHint": false, "destructiveHint": false, "openWorldHint": true }
            }
            """);

    @RegisterExtension
    static QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, BankChatModel.class, BankChatModelSupplier.class)
                    .addPackage(McpMockServer.class.getPackage()))
            .overrideConfigKey("quarkus.langchain4j.mcp.bank.transport-type", "streamable-http")
            .overrideConfigKey("quarkus.langchain4j.mcp.bank.require-approval", "side-effects")
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.api-key", "whatever")
            .overrideRuntimeConfigKey("quarkus.langchain4j.mcp.bank.protocol-version", ModernMcpMockServer.PROTOCOL_VERSION)
            .overrideRuntimeConfigKey("quarkus.langchain4j.mcp.bank.url", wiremockUrlForConfig(BANK_PATH));

    @RegisterAiService(chatLanguageModelSupplier = BankChatModelSupplier.class)
    @ApplicationScoped
    public interface Assistant {

        @McpToolBox("bank")
        Result<String> chat(@MemoryId String memoryId, @UserMessage String message);

        // has no @McpToolBox: it resumes with the tools of the method that suspended
        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @Inject
    Assistant assistant;

    @BeforeEach
    void setUp() {
        McpMockServer.modern(wiremock(), BANK_PATH).reset()
                .stubInitialization()
                .stubTools(GET_BALANCE, TRANSFER_MONEY)
                .stubToolCall("get_balance", "{}", "1250 EUR")
                .stubToolCall("transfer_money", "{\"recipient\":\"Bob\",\"amount\":50}", "Transferred 50 EUR to Bob");
        resetRequests();
    }

    @Test
    @ActivateRequestContext
    void suspendsWithoutCallingTheServer() {
        Result<String> suspended = assistant.chat("suspends", "Send 50 EUR to Bob");

        ToolApprovalRequest request = suspended.toolApprovalRequest();
        assertThat(request).isNotNull();
        assertThat(request.toolCalls()).extracting(ToolCallWithStatus::status)
                .containsExactly(ToolCallWithStatus.Status.ALLOWED, ToolCallWithStatus.Status.APPROVAL_REQUIRED);
        assertThat(request.pendingToolCalls().get(0).toolExecutionRequest().name()).isEqualTo("transfer_money");
        wiremock().verifyThat(0, toolCallOf("get_balance"));
        wiremock().verifyThat(0, toolCallOf("transfer_money"));
    }

    @Test
    @ActivateRequestContext
    void approvedCallIsSentToTheServer() {
        Result<String> suspended = assistant.chat("approves", "Send 50 EUR to Bob");

        // the request goes to the person who approves and comes back, for example as JSON
        ToolApprovalRequest request = ToolApprovalRequest.fromJson(suspended.toolApprovalRequest().toJson());
        Result<String> resumed = assistant.resume("approves", request.approveAll());

        assertThat(resumed.toolApprovalRequest()).isNull();
        assertThat(resumed.content()).isEqualTo("[get_balance: 1250 EUR][transfer_money: Transferred 50 EUR to Bob]");
        wiremock().verifyThat(1, toolCallOf("get_balance"));
        wiremock().verifyThat(1, toolCallOf("transfer_money"));
    }

    @Test
    @ActivateRequestContext
    void rejectedCallIsNotSentToTheServer() {
        Result<String> suspended = assistant.chat("rejects", "Send 50 EUR to Bob");

        Result<String> resumed = assistant.resume("rejects",
                suspended.toolApprovalRequest().rejectAll("The user did not approve this transfer."));

        assertThat(resumed.content())
                .isEqualTo("[get_balance: 1250 EUR][transfer_money: The user did not approve this transfer.]");
        wiremock().verifyThat(1, toolCallOf("get_balance"));
        wiremock().verifyThat(0, toolCallOf("transfer_money"));
    }

    private static RequestPatternBuilder toolCallOf(String toolName) {
        return postRequestedFor(urlPathEqualTo(BANK_PATH))
                .withRequestBody(matchingJsonPath("$.method", equalTo("tools/call")))
                .withRequestBody(matchingJsonPath("$.params.name", equalTo(toolName)));
    }

    /**
     * Calls {@code get_balance} and {@code transfer_money} in one response when it gets a user message, and answers
     * with the results of the tools once it has them.
     */
    public static class BankChatModel implements ChatModel {

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            List<ChatMessage> messages = chatRequest.messages();
            ChatMessage last = messages.get(messages.size() - 1);
            if (last instanceof ToolExecutionResultMessage) {
                StringBuilder answer = new StringBuilder();
                for (ChatMessage message : messages) {
                    if (message instanceof ToolExecutionResultMessage result) {
                        answer.append('[').append(result.toolName()).append(": ").append(result.text()).append(']');
                    }
                }
                return ChatResponse.builder().aiMessage(AiMessage.from(answer.toString())).build();
            }
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from(
                            ToolExecutionRequest.builder().id("1").name("get_balance").arguments("{}").build(),
                            ToolExecutionRequest.builder().id("2").name("transfer_money")
                                    .arguments("{\"recipient\":\"Bob\",\"amount\":50}").build()))
                    .build();
        }
    }

    public static class BankChatModelSupplier implements Supplier<ChatModel> {

        @Override
        public ChatModel get() {
            return new BankChatModel();
        }
    }
}
