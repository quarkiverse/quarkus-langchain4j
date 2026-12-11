package io.quarkiverse.langchain4j.mcp.test;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
import dev.langchain4j.service.tool.policy.PendingToolCall;
import dev.langchain4j.service.tool.policy.RequestedToolCall;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import dev.langchain4j.service.tool.policy.ToolCallApprover;
import dev.langchain4j.service.tool.policy.ToolCallApproverDecision;
import dev.langchain4j.service.tool.policy.ToolCallApproverRequest;
import dev.langchain4j.service.tool.policy.ToolCallApproverResult;
import dev.langchain4j.service.tool.policy.ToolCallPolicy;
import dev.langchain4j.service.tool.policy.ToolCallPolicyDecision;
import dev.langchain4j.service.tool.policy.ToolCallPolicyRequest;
import dev.langchain4j.service.tool.policy.ToolCallPolicyResult;
import dev.langchain4j.service.tool.policy.ToolCallWithStatus;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.mcp.runtime.McpToolBox;
import io.quarkiverse.langchain4j.mcp.test.mock.McpMockServer;
import io.quarkiverse.langchain4j.mcp.test.mock.McpTool;
import io.quarkiverse.langchain4j.mcp.test.mock.ModernMcpMockServer;
import io.quarkiverse.langchain4j.testing.internal.WiremockAware;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * An AI service decides about the calls that {@code quarkus.langchain4j.mcp.<client>.require-approval} requires
 * approval for: a call that its tool call policy denies never runs, a call that its tool call approver approves runs
 * without a person, and a call that the approver escalates waits for a person.
 */
public class McpToolApprovalWithApproverTest extends WiremockAware {

    private static final String BANK_PATH = "/mcp/tool-approval-with-approver/bank";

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
              }
            }
            """);

    @RegisterExtension
    static QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, TransferChatModel.class, TransferChatModelSupplier.class,
                            TransferPolicy.class, TransferPolicySupplier.class, TransferApprover.class,
                            TransferApproverSupplier.class)
                    .addPackage(McpMockServer.class.getPackage()))
            .overrideConfigKey("quarkus.langchain4j.mcp.bank.transport-type", "streamable-http")
            .overrideConfigKey("quarkus.langchain4j.mcp.bank.require-approval", "always")
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.api-key", "whatever")
            .overrideRuntimeConfigKey("quarkus.langchain4j.mcp.bank.protocol-version", ModernMcpMockServer.PROTOCOL_VERSION)
            .overrideRuntimeConfigKey("quarkus.langchain4j.mcp.bank.url", wiremockUrlForConfig(BANK_PATH));

    @RegisterAiService(chatLanguageModelSupplier = TransferChatModelSupplier.class, toolCallPolicySupplier = TransferPolicySupplier.class, toolCallApproverSupplier = TransferApproverSupplier.class)
    @ApplicationScoped
    public interface Assistant {

        @McpToolBox("bank")
        Result<String> chat(@MemoryId String memoryId, @UserMessage String message);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @Inject
    Assistant assistant;

    @BeforeEach
    void setUp() {
        McpMockServer.modern(wiremock(), BANK_PATH).reset()
                .stubInitialization()
                .stubTools(TRANSFER_MONEY)
                .stubToolCall("transfer_money", "{\"recipient\":\"Bob\",\"amount\":50}", "Transferred 50 EUR to Bob")
                .stubToolCall("transfer_money", "{\"recipient\":\"Bob\",\"amount\":500}", "Transferred 500 EUR to Bob");
        resetRequests();
    }

    @Test
    @ActivateRequestContext
    void aCallTheApproverApprovesRunsWithoutAPerson() {
        Result<String> result = assistant.chat("approved", "Send 50 EUR to Bob");

        assertThat(result.toolApprovalRequest()).isNull();
        assertThat(result.content()).isEqualTo("[transfer_money: Transferred 50 EUR to Bob]");
        wiremock().verifyThat(1, transfers());
    }

    @Test
    @ActivateRequestContext
    void aCallTheApproverEscalatesWaitsForAPerson() {
        Result<String> suspended = assistant.chat("allowed", "Send 500 EUR to Bob");

        assertThat(suspended.toolApprovalRequest()).isNotNull();
        assertThat(suspended.toolApprovalRequest().toolCalls()).extracting(ToolCallWithStatus::status)
                .containsExactly(ToolCallWithStatus.Status.APPROVAL_REQUIRED);
        wiremock().verifyThat(0, transfers());

        Result<String> resumed = assistant.resume("allowed", suspended.toolApprovalRequest().approveAll());

        assertThat(resumed.content()).isEqualTo("[transfer_money: Transferred 500 EUR to Bob]");
        wiremock().verifyThat(1, transfers());
    }

    @Test
    @ActivateRequestContext
    void aCallThePolicyDeniesNeverRuns() {
        Result<String> result = assistant.chat("denied", "Send 50 EUR to Mallory");

        assertThat(result.toolApprovalRequest()).isNull();
        assertThat(result.content()).isEqualTo("[transfer_money: Transfers to Mallory are not allowed.]");
        wiremock().verifyThat(0, transfers());
    }

    private static RequestPatternBuilder transfers() {
        return postRequestedFor(urlPathEqualTo(BANK_PATH))
                .withRequestBody(matchingJsonPath("$.method", equalTo("tools/call")))
                .withRequestBody(matchingJsonPath("$.params.name", equalTo("transfer_money")));
    }

    /**
     * Denies transfers to Mallory, and leaves the other calls to what the MCP client requires.
     */
    public static class TransferPolicy implements ToolCallPolicy {

        @Override
        public ToolCallPolicyResult decide(ToolCallPolicyRequest request) {
            List<ToolCallPolicyDecision> decisions = new ArrayList<>();
            for (RequestedToolCall call : request.toolCalls()) {
                if ("Mallory".equals(call.toolArgumentsAsMap().get("recipient"))) {
                    decisions.add(ToolCallPolicyDecision.deny("Transfers to Mallory are not allowed."));
                } else {
                    decisions.add(ToolCallPolicyDecision.allow());
                }
            }
            return ToolCallPolicyResult.from(decisions);
        }
    }

    /**
     * Approves transfers up to 100 EUR in the place of a person, and escalates the others.
     */
    public static class TransferApprover implements ToolCallApprover {

        @Override
        public ToolCallApproverResult decide(ToolCallApproverRequest request) {
            List<ToolCallApproverDecision> decisions = new ArrayList<>();
            for (PendingToolCall call : request.pendingToolCalls()) {
                if (((Number) call.toolArgumentsAsMap().get("amount")).intValue() <= 100) {
                    decisions.add(ToolCallApproverDecision.approve());
                } else {
                    decisions.add(ToolCallApproverDecision.escalate("Transfer over 100 EUR"));
                }
            }
            return ToolCallApproverResult.from(decisions);
        }
    }

    @ApplicationScoped
    public static class TransferApproverSupplier implements Supplier<ToolCallApprover> {

        @Override
        public ToolCallApprover get() {
            return new TransferApprover();
        }
    }

    @ApplicationScoped
    public static class TransferPolicySupplier implements Supplier<ToolCallPolicy> {

        @Override
        public ToolCallPolicy get() {
            return new TransferPolicy();
        }
    }

    /**
     * Calls {@code transfer_money} for a message like "Send 50 EUR to Bob", and answers with the result of the tool.
     */
    public static class TransferChatModel implements ChatModel {

        private static final Pattern TRANSFER = Pattern.compile("Send (\\d+) EUR to (\\w+)");

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            List<ChatMessage> messages = chatRequest.messages();
            ChatMessage last = messages.get(messages.size() - 1);
            if (last instanceof ToolExecutionResultMessage result) {
                return ChatResponse.builder()
                        .aiMessage(AiMessage.from("[" + result.toolName() + ": " + result.text() + "]"))
                        .build();
            }
            Matcher transfer = TRANSFER.matcher(((dev.langchain4j.data.message.UserMessage) last).singleText());
            if (!transfer.find()) {
                throw new IllegalStateException("Unexpected message: " + last);
            }
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from(ToolExecutionRequest.builder().id("1").name("transfer_money")
                            .arguments("{\"recipient\":\"" + transfer.group(2) + "\",\"amount\":" + transfer.group(1) + "}")
                            .build()))
                    .build();
        }
    }

    public static class TransferChatModelSupplier implements Supplier<ChatModel> {

        @Override
        public ChatModel get() {
            return new TransferChatModel();
        }
    }
}
