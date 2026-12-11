package io.quarkiverse.langchain4j.test.toolapproval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import io.quarkiverse.langchain4j.ModelName;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.arc.Unremovable;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * The model that an invocation selects with a {@link ModelName} argument is not kept with its suspension: the resume
 * method takes the name too, so that the conversation continues on the same model.
 */
public class ResumeWithModelNameTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, BankTools.class, ToolCallingChatModel.class, CountingChatModel.class,
                            DefaultModelSupplier.class, NamedModelProducer.class));

    static final AtomicInteger defaultModelCalls = new AtomicInteger();
    static final AtomicInteger namedModelCalls = new AtomicInteger();

    @RegisterAiService(chatLanguageModelSupplier = DefaultModelSupplier.class, tools = BankTools.class)
    @ApplicationScoped
    public interface Assistant {

        Result<String> chat(@MemoryId String memoryId, @UserMessage String message, @ModelName String model);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response, @ModelName String model);
    }

    @Inject
    Assistant assistant;

    @BeforeEach
    void reset() {
        BankTools.CALLS.clear();
        defaultModelCalls.set(0);
        namedModelCalls.set(0);
    }

    @Test
    @ActivateRequestContext
    void theResumedInvocationContinuesOnTheNamedModel() {
        Result<String> suspended = assistant.chat("named", "Send 50 EUR to Bob", "named");
        assertThat(namedModelCalls).hasValue(1);

        Result<String> resumed = assistant.resume("named", suspended.toolApprovalRequest().approveAll(), "named");

        assertThat(resumed.content()).isEqualTo("[getBalance: 1250 EUR][transferMoney: Transferred 50 EUR to Bob]");
        assertThat(namedModelCalls).hasValue(2);
        assertThat(defaultModelCalls).hasValue(0);
    }

    public static class CountingChatModel implements ChatModel {

        private final ToolCallingChatModel delegate = new ToolCallingChatModel();
        private final AtomicInteger calls;

        CountingChatModel(AtomicInteger calls) {
            this.calls = calls;
        }

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            calls.incrementAndGet();
            return delegate.doChat(chatRequest);
        }
    }

    public static class DefaultModelSupplier implements Supplier<ChatModel> {

        @Override
        public ChatModel get() {
            return new CountingChatModel(defaultModelCalls);
        }
    }

    @Singleton
    public static class NamedModelProducer {

        @Produces
        @Singleton
        @Unremovable
        @ModelName("named")
        public ChatModel named() {
            return new CountingChatModel(namedModelCalls);
        }
    }
}
