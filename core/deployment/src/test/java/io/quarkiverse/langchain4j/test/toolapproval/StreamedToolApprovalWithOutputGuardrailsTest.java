package io.quarkiverse.langchain4j.test.toolapproval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.guardrail.OutputGuardrail;
import dev.langchain4j.guardrail.OutputGuardrailResult;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.guardrail.OutputGuardrails;
import dev.langchain4j.service.tool.policy.ToolApprovalRequest;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.guardrails.OutputGuardrailAccumulator;
import io.quarkiverse.langchain4j.guardrails.OutputTokenAccumulator;
import io.quarkiverse.langchain4j.runtime.aiservice.ChatEvent;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Multi;

/**
 * A streamed method with output guardrails suspends like one without: the stream ends with the tool calls to approve,
 * and the output guardrails wait for the response of the resumed invocation, as they do for a blocking method.
 */
public class StreamedToolApprovalWithOutputGuardrailsTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, BankTools.class, Shouting.class, SecondAnswerRequired.class,
                            PassThroughAccumulator.class, ToolCallingChatModel.class, ToolCallingStreamingChatModel.class,
                            ToolCallingStreamingChatModel.ModelSupplier.class));

    @RegisterAiService(streamingChatLanguageModelSupplier = ToolCallingStreamingChatModel.ModelSupplier.class, tools = BankTools.class)
    @ApplicationScoped
    public interface Assistant {

        @OutputGuardrails(Shouting.class)
        Multi<ChatEvent> chat(@MemoryId String memoryId, @UserMessage String message);

        @OutputGuardrails(Shouting.class)
        @OutputGuardrailAccumulator(PassThroughAccumulator.class)
        Multi<ChatEvent> chatWithAccumulator(@MemoryId String memoryId, @UserMessage String message);

        @OutputGuardrails(SecondAnswerRequired.class)
        Multi<ChatEvent> chatWithRetry(@MemoryId String memoryId, @UserMessage String message);

        Multi<ChatEvent> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @Inject
    Assistant assistant;

    @BeforeEach
    void reset() {
        BankTools.CALLS.clear();
        Shouting.CALLS.set(0);
    }

    @Test
    @ActivateRequestContext
    void theSuspensionReachesTheCaller() {
        List<ChatEvent> suspended = assistant.chat("guarded", "Send 50 EUR to Bob").collect().asList().await()
                .indefinitely();

        // there is no response to guard yet
        assertThat(Shouting.CALLS).hasValue(0);
        assertThat(BankTools.CALLS).isEmpty();
        assertThat(suspended).hasSize(1);
        assertThat(suspended.get(0)).isInstanceOf(ChatEvent.ToolApprovalRequestedEvent.class);
        ToolApprovalRequest request = ((ChatEvent.ToolApprovalRequestedEvent) suspended.get(0)).getToolApprovalRequest();
        assertThat(request.pendingToolCalls()).hasSize(1);

        List<ChatEvent> resumed = assistant.resume("guarded", request.approveAll()).collect().asList().await()
                .indefinitely();

        assertThat(BankTools.CALLS).containsExactly("getBalance", "transferMoney");
        assertThat(Shouting.CALLS).hasValue(1);
        assertThat(resumed).hasSize(1);
        assertThat(resumed.get(0)).isInstanceOf(ChatEvent.AccumulatedResponseEvent.class);
        assertThat(((ChatEvent.AccumulatedResponseEvent) resumed.get(0)).getMessage())
                .isEqualTo("[GETBALANCE: 1250 EUR][TRANSFERMONEY: TRANSFERRED 50 EUR TO BOB]");
    }

    @Test
    @ActivateRequestContext
    void theSuspensionReachesTheCallerWithAnAccumulator() {
        List<ChatEvent> suspended = assistant.chatWithAccumulator("accumulated", "Send 50 EUR to Bob").collect().asList()
                .await().indefinitely();

        assertThat(BankTools.CALLS).isEmpty();
        ChatEvent last = suspended.get(suspended.size() - 1);
        assertThat(last).isInstanceOf(ChatEvent.ToolApprovalRequestedEvent.class);
        ToolApprovalRequest request = ((ChatEvent.ToolApprovalRequestedEvent) last).getToolApprovalRequest();

        List<ChatEvent> resumed = assistant.resume("accumulated", request.approveAll()).collect().asList().await()
                .indefinitely();

        assertThat(BankTools.CALLS).containsExactly("getBalance", "transferMoney");
        assertThat(resumed).hasSize(1);
        assertThat(((ChatEvent.AccumulatedResponseEvent) resumed.get(0)).getMessage())
                .isEqualTo("[GETBALANCE: 1250 EUR][TRANSFERMONEY: TRANSFERRED 50 EUR TO BOB]");
    }

    @Test
    @ActivateRequestContext
    void aRetryOfTheResumedInvocationDoesNotRunTheApprovedToolsAgain() {
        List<ChatEvent> suspended = assistant.chatWithRetry("retried", "Send 50 EUR to Bob").collect().asList().await()
                .indefinitely();
        ToolApprovalRequest request = ((ChatEvent.ToolApprovalRequestedEvent) suspended.get(0)).getToolApprovalRequest();

        List<ChatEvent> resumed = assistant.resume("retried", request.approveAll()).collect().asList().await()
                .indefinitely();

        assertThat(BankTools.CALLS).containsExactly("getBalance", "transferMoney");
        assertThat(resumed).hasSize(1);
        assertThat(((ChatEvent.AccumulatedResponseEvent) resumed.get(0)).getMessage())
                .isEqualTo("[getBalance: 1250 EUR][transferMoney: Transferred 50 EUR to Bob]");
    }

    @ApplicationScoped
    public static class Shouting implements OutputGuardrail {

        static final AtomicInteger CALLS = new AtomicInteger();

        @Override
        public OutputGuardrailResult validate(AiMessage responseFromLLM) {
            CALLS.incrementAndGet();
            return successWith(responseFromLLM.text().toUpperCase());
        }
    }

    @ApplicationScoped
    public static class SecondAnswerRequired implements OutputGuardrail {

        private final AtomicInteger answers = new AtomicInteger();

        @Override
        public OutputGuardrailResult validate(AiMessage responseFromLLM) {
            return answers.incrementAndGet() == 1 ? retry("Try again") : success();
        }
    }

    @ApplicationScoped
    public static class PassThroughAccumulator implements OutputTokenAccumulator {

        @Override
        public Multi<String> accumulate(Multi<String> tokens) {
            return tokens;
        }
    }
}
