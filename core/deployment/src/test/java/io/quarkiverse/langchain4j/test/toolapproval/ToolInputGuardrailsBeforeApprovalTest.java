package io.quarkiverse.langchain4j.test.toolapproval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.policy.ToolApprovalRequest;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import dev.langchain4j.service.tool.policy.ToolCallWithStatus;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.guardrails.ToolInputGuardrail;
import io.quarkiverse.langchain4j.guardrails.ToolInputGuardrailRequest;
import io.quarkiverse.langchain4j.guardrails.ToolInputGuardrailResult;
import io.quarkiverse.langchain4j.guardrails.ToolInputGuardrails;
import io.quarkiverse.langchain4j.runtime.aiservice.ChatEvent;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Multi;

/**
 * The input guardrails of a tool run before its call is sent for approval: a call they reject is not sent, and the
 * call that is approved is the call that runs, with the arguments as the guardrails left them.
 */
public class ToolInputGuardrailsBeforeApprovalTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, StreamedAssistant.class, TransferTools.class, RecipientGuardrail.class,
                            TransferringChatModel.class, TransferringChatModel.ModelSupplier.class,
                            TransferringStreamingChatModel.class, TransferringStreamingChatModel.ModelSupplier.class));

    @RegisterAiService(chatLanguageModelSupplier = TransferringChatModel.ModelSupplier.class, tools = TransferTools.class)
    @ApplicationScoped
    public interface Assistant {

        Result<String> chat(@MemoryId String memoryId, @UserMessage String recipient);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @RegisterAiService(streamingChatLanguageModelSupplier = TransferringStreamingChatModel.ModelSupplier.class, tools = TransferTools.class)
    @ApplicationScoped
    public interface StreamedAssistant {

        Multi<ChatEvent> chat(@MemoryId String memoryId, @UserMessage String recipient);

        Multi<ChatEvent> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @ApplicationScoped
    public static class TransferTools {

        static final List<String> RECIPIENTS = new CopyOnWriteArrayList<>();

        @Tool(value = "Transfers money to another account", requiresApproval = true)
        @ToolInputGuardrails(RecipientGuardrail.class)
        public String transfer(String recipient) {
            RECIPIENTS.add(recipient);
            return "Transferred to " + recipient;
        }
    }

    /**
     * Rejects transfers to mallory, and replaces any other recipient with its account.
     */
    @ApplicationScoped
    public static class RecipientGuardrail implements ToolInputGuardrail {

        static final AtomicInteger EXECUTIONS = new AtomicInteger();

        @Override
        public ToolInputGuardrailResult validate(ToolInputGuardrailRequest request) {
            EXECUTIONS.incrementAndGet();
            if (request.arguments().contains("mallory")) {
                return ToolInputGuardrailResult.failure("mallory is not a known recipient");
            }
            return ToolInputGuardrailResult.successWith(ToolExecutionRequest.builder()
                    .id(request.executionRequest().id())
                    .name(request.executionRequest().name())
                    .arguments(request.arguments().replace("bob", "account of bob"))
                    .build());
        }
    }

    /**
     * Calls {@code transfer} with the text of the user message as the recipient, and answers with the result of the tool
     * once it has it.
     */
    public static class TransferringChatModel implements ChatModel {

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            List<ChatMessage> messages = chatRequest.messages();
            ChatMessage last = messages.get(messages.size() - 1);
            if (last instanceof ToolExecutionResultMessage result) {
                return ChatResponse.builder().aiMessage(AiMessage.from(result.text())).build();
            }
            String recipient = ((dev.langchain4j.data.message.UserMessage) last).singleText();
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from(ToolExecutionRequest.builder().id("1").name("transfer")
                            .arguments("{\"recipient\":\"" + recipient + "\"}").build()))
                    .build();
        }

        public static class ModelSupplier implements Supplier<ChatModel> {

            @Override
            public ChatModel get() {
                return new TransferringChatModel();
            }
        }
    }

    public static class TransferringStreamingChatModel implements StreamingChatModel {

        private final TransferringChatModel delegate = new TransferringChatModel();

        @Override
        public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
            ChatResponse response = delegate.doChat(chatRequest);
            if (response.aiMessage().text() != null) {
                handler.onPartialResponse(response.aiMessage().text());
            }
            handler.onCompleteResponse(response);
        }

        public static class ModelSupplier implements Supplier<StreamingChatModel> {

            @Override
            public StreamingChatModel get() {
                return new TransferringStreamingChatModel();
            }
        }
    }

    @Inject
    Assistant assistant;

    @Inject
    StreamedAssistant streamedAssistant;

    @BeforeEach
    void reset() {
        TransferTools.RECIPIENTS.clear();
        RecipientGuardrail.EXECUTIONS.set(0);
    }

    @Test
    @ActivateRequestContext
    void aCallTheGuardrailRejectsIsNotSentForApproval() {
        Result<String> result = assistant.chat("rejected", "mallory");

        assertThat(result.toolApprovalRequest()).isNull();
        assertThat(result.content()).isEqualTo("Input validation failed: mallory is not a known recipient");
        assertThat(TransferTools.RECIPIENTS).isEmpty();
        assertThat(RecipientGuardrail.EXECUTIONS).hasValue(1);
    }

    @Test
    @ActivateRequestContext
    void theCallSentForApprovalIsTheCallTheGuardrailLeft() {
        Result<String> suspended = assistant.chat("rewritten", "bob");

        ToolApprovalRequest request = suspended.toolApprovalRequest();
        assertThat(request.pendingToolCalls()).hasSize(1);
        assertThat(request.pendingToolCalls().get(0).toolExecutionRequest().arguments())
                .isEqualTo("{\"recipient\":\"account of bob\"}");
        assertThat(TransferTools.RECIPIENTS).isEmpty();

        Result<String> resumed = assistant.resume("rewritten", request.approveAll());

        assertThat(resumed.content()).isEqualTo("Transferred to account of bob");
        assertThat(TransferTools.RECIPIENTS).containsExactly("account of bob");
        // the approved call runs as it was approved: the guardrail does not see it again
        assertThat(RecipientGuardrail.EXECUTIONS).hasValue(1);
    }

    @Test
    @ActivateRequestContext
    void aStreamedCallTheGuardrailRejectsIsNotSentForApproval() {
        List<ChatEvent> events = streamedAssistant.chat("streamed-rejected", "mallory").collect().asList().await()
                .indefinitely();

        ChatEvent last = events.get(events.size() - 1);
        assertThat(last).isInstanceOf(ChatEvent.ChatCompletedEvent.class);
        assertThat(((ChatEvent.ChatCompletedEvent) last).getChatResponse().aiMessage().text())
                .isEqualTo("Input validation failed: mallory is not a known recipient");
        assertThat(TransferTools.RECIPIENTS).isEmpty();
        assertThat(RecipientGuardrail.EXECUTIONS).hasValue(1);
    }

    @Test
    @ActivateRequestContext
    void theStreamedCallSentForApprovalIsTheCallTheGuardrailLeft() {
        List<ChatEvent> suspended = streamedAssistant.chat("streamed-rewritten", "bob").collect().asList().await()
                .indefinitely();

        ChatEvent last = suspended.get(suspended.size() - 1);
        assertThat(last).isInstanceOf(ChatEvent.ToolApprovalRequestedEvent.class);
        ToolApprovalRequest request = ((ChatEvent.ToolApprovalRequestedEvent) last).getToolApprovalRequest();
        assertThat(request.pendingToolCalls().get(0).toolExecutionRequest().arguments())
                .isEqualTo("{\"recipient\":\"account of bob\"}");
        assertThat(request.pendingToolCalls().get(0).status()).isEqualTo(ToolCallWithStatus.Status.APPROVAL_REQUIRED);

        List<ChatEvent> resumed = streamedAssistant.resume("streamed-rewritten", request.approveAll()).collect().asList()
                .await().indefinitely();

        assertThat(((ChatEvent.ChatCompletedEvent) resumed.get(resumed.size() - 1)).getChatResponse().aiMessage().text())
                .isEqualTo("Transferred to account of bob");
        assertThat(TransferTools.RECIPIENTS).containsExactly("account of bob");
        assertThat(RecipientGuardrail.EXECUTIONS).hasValue(1);
    }
}
