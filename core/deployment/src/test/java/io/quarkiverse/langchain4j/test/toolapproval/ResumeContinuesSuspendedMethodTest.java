package io.quarkiverse.langchain4j.test.toolapproval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.guardrail.OutputGuardrail;
import dev.langchain4j.guardrail.OutputGuardrailResult;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.IllegalConfigurationException;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.guardrail.OutputGuardrails;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A resumed invocation continues the method that suspended: the response format and the output guardrails of that
 * method apply, and the resume method returns its type.
 */
public class ResumeContinuesSuspendedMethodTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, Receipt.class, BankTools.class, Shouting.class, JsonCapableChatModel.class,
                            JsonCapableChatModelSupplier.class));

    public record Receipt(String recipient, int amount) {
    }

    @RegisterAiService(chatLanguageModelSupplier = JsonCapableChatModelSupplier.class, tools = BankTools.class)
    @ApplicationScoped
    public interface Assistant {

        @OutputGuardrails(Shouting.class)
        Result<String> chat(@MemoryId String memoryId, @UserMessage String message);

        Result<Receipt> pay(@MemoryId String memoryId, @UserMessage String message);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);

        Result<Receipt> resumePayment(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @Inject
    Assistant assistant;

    @BeforeEach
    void reset() {
        BankTools.CALLS.clear();
        JsonCapableChatModel.lastResponseFormat = null;
    }

    @Test
    @ActivateRequestContext
    void theOutputGuardrailsOfTheSuspendedMethodApply() {
        Result<String> suspended = assistant.chat("guardrails", "Send 50 EUR to Bob");

        // resume() has no output guardrails of its own
        Result<String> resumed = assistant.resume("guardrails", suspended.toolApprovalRequest().approveAll());

        assertThat(resumed.content()).isEqualTo("[GETBALANCE: 1250 EUR][TRANSFERMONEY: TRANSFERRED 50 EUR TO BOB]");
    }

    @Test
    @ActivateRequestContext
    void theResponseFormatOfTheSuspendedMethodApplies() {
        Result<Receipt> suspended = assistant.pay("format", "Send 50 EUR to Bob");

        Result<Receipt> resumed = assistant.resumePayment("format", suspended.toolApprovalRequest().approveAll());

        assertThat(JsonCapableChatModel.lastResponseFormat).isEqualTo(ResponseFormatType.JSON);
        assertThat(resumed.content()).isEqualTo(new Receipt("Bob", 50));
    }

    @Test
    @ActivateRequestContext
    void aResumeMethodOfAnotherTypeCannotResume() {
        Result<Receipt> suspended = assistant.pay("mismatch", "Send 50 EUR to Bob");
        ToolApprovalResponse response = suspended.toolApprovalRequest().approveAll();

        try {
            assistant.resume("mismatch", response);
            fail("A method that returns text cannot resume a method that returns a Receipt");
        } catch (IllegalConfigurationException expected) {
            assertThat(expected).hasMessageContaining("Assistant#resume' cannot resume an invocation of 'pay'");
        }
        // nothing ran, and the suspension is still there for the right method
        assertThat(BankTools.CALLS).isEmpty();
        assertThat(assistant.resumePayment("mismatch", response).content()).isEqualTo(new Receipt("Bob", 50));
    }

    @ApplicationScoped
    public static class Shouting implements OutputGuardrail {

        @Override
        public OutputGuardrailResult validate(AiMessage responseFromLLM) {
            return successWith(responseFromLLM.text().toUpperCase());
        }
    }

    /**
     * Like {@link ToolCallingChatModel}, and answers with a receipt as JSON when the request asks for JSON.
     */
    public static class JsonCapableChatModel implements ChatModel {

        static volatile ResponseFormatType lastResponseFormat;

        @Override
        public Set<Capability> supportedCapabilities() {
            return Set.of(Capability.RESPONSE_FORMAT_JSON_SCHEMA);
        }

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            lastResponseFormat = chatRequest.responseFormat() == null ? null : chatRequest.responseFormat().type();
            List<ChatMessage> messages = chatRequest.messages();
            ChatMessage last = messages.get(messages.size() - 1);
            if (last instanceof ToolExecutionResultMessage) {
                if (lastResponseFormat == ResponseFormatType.JSON) {
                    return ChatResponse.builder().aiMessage(AiMessage.from("{\"recipient\":\"Bob\",\"amount\":50}")).build();
                }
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
                            ToolExecutionRequest.builder().id("1").name("getBalance").arguments("{}").build(),
                            ToolExecutionRequest.builder().id("2").name("transferMoney")
                                    .arguments("{\"recipient\":\"Bob\",\"amount\":50}").build()))
                    .build();
        }
    }

    public static class JsonCapableChatModelSupplier implements Supplier<ChatModel> {

        @Override
        public ChatModel get() {
            return new JsonCapableChatModel();
        }
    }
}
