package io.quarkiverse.langchain4j.test.toolapproval;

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

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.langchain4j.service.tool.ToolProvider;
import dev.langchain4j.service.tool.ToolProviderRequest;
import dev.langchain4j.service.tool.ToolProviderResult;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A small memory window can drop the user message of a conversation while its tool calls wait for approval. The
 * invocation is resumed all the same, and the tool providers are still asked for their tools.
 */
public class ResumeWithoutUserMessageInMemoryTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, DynamicAssistant.class, BankTools.class, TwoRoundsChatModel.class,
                            TwoRoundsChatModelSupplier.class, RatesToolProvider.class, RatesToolProviderSupplier.class,
                            DynamicRatesToolProviderSupplier.class))
            // the user message, a first round of tools and the reply that waits for approval are four messages
            .overrideConfigKey("quarkus.langchain4j.chat-memory.memory-window.max-messages", "3");

    @RegisterAiService(chatLanguageModelSupplier = TwoRoundsChatModelSupplier.class, tools = BankTools.class, toolProviderSupplier = RatesToolProviderSupplier.class)
    @ApplicationScoped
    public interface Assistant {

        Result<String> chat(@MemoryId String memoryId, @UserMessage String message);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @RegisterAiService(chatLanguageModelSupplier = TwoRoundsChatModelSupplier.class, tools = BankTools.class, toolProviderSupplier = DynamicRatesToolProviderSupplier.class)
    @ApplicationScoped
    public interface DynamicAssistant {

        Result<String> chat(@MemoryId String memoryId, @UserMessage String message);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @Inject
    Assistant assistant;

    @Inject
    DynamicAssistant dynamicAssistant;

    @BeforeEach
    void reset() {
        BankTools.CALLS.clear();
    }

    @Test
    @ActivateRequestContext
    void resumesWithAToolProvider() {
        Result<String> suspended = assistant.chat("static", "Send 50 EUR to Bob");
        assertThat(BankTools.CALLS).containsExactly("getBalance");

        Result<String> resumed = assistant.resume("static", suspended.toolApprovalRequest().approveAll());

        assertThat(BankTools.CALLS).containsExactly("getBalance", "transferMoney");
        assertThat(resumed.content()).isEqualTo("Done: Transferred 50 EUR to Bob");
    }

    @Test
    @ActivateRequestContext
    void resumesWithADynamicToolProvider() {
        Result<String> suspended = dynamicAssistant.chat("dynamic", "Send 50 EUR to Bob");
        assertThat(BankTools.CALLS).containsExactly("getBalance");

        Result<String> resumed = dynamicAssistant.resume("dynamic", suspended.toolApprovalRequest().approveAll());

        assertThat(BankTools.CALLS).containsExactly("getBalance", "transferMoney");
        assertThat(resumed.content()).isEqualTo("Done: Transferred 50 EUR to Bob");
    }

    /**
     * Calls {@code getBalance}, then {@code transferMoney} in a second round, and answers with the result of the
     * transfer.
     */
    public static class TwoRoundsChatModel implements ChatModel {

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            List<ChatMessage> messages = chatRequest.messages();
            ChatMessage last = messages.get(messages.size() - 1);
            if (last instanceof ToolExecutionResultMessage result) {
                if ("getBalance".equals(result.toolName())) {
                    return ChatResponse.builder()
                            .aiMessage(AiMessage.from(ToolExecutionRequest.builder().id("2").name("transferMoney")
                                    .arguments("{\"recipient\":\"Bob\",\"amount\":50}").build()))
                            .build();
                }
                return ChatResponse.builder().aiMessage(AiMessage.from("Done: " + result.text())).build();
            }
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from(
                            ToolExecutionRequest.builder().id("1").name("getBalance").arguments("{}").build()))
                    .build();
        }
    }

    public static class TwoRoundsChatModelSupplier implements Supplier<ChatModel> {

        @Override
        public ChatModel get() {
            return new TwoRoundsChatModel();
        }
    }

    /**
     * Provides a tool that the model never calls.
     */
    public static class RatesToolProvider implements ToolProvider {

        private final boolean dynamic;

        RatesToolProvider(boolean dynamic) {
            this.dynamic = dynamic;
        }

        @Override
        public boolean isDynamic() {
            return dynamic;
        }

        @Override
        public ToolProviderResult provideTools(ToolProviderRequest request) {
            ToolSpecification rates = ToolSpecification.builder().name("getRates").description("Returns the rates").build();
            return ToolProviderResult.builder().add(rates, new ToolExecutor() {
                @Override
                public String execute(ToolExecutionRequest toolExecutionRequest, Object memoryId) {
                    return "1 EUR = 1 EUR";
                }

                @Override
                public dev.langchain4j.service.tool.ToolExecutionResult executeWithContext(
                        ToolExecutionRequest toolExecutionRequest, InvocationContext invocationContext) {
                    return dev.langchain4j.service.tool.ToolExecutionResult.builder().resultText("1 EUR = 1 EUR").build();
                }
            }).build();
        }
    }

    @ApplicationScoped
    public static class RatesToolProviderSupplier implements Supplier<ToolProvider> {

        @Override
        public ToolProvider get() {
            return new RatesToolProvider(false);
        }
    }

    @ApplicationScoped
    public static class DynamicRatesToolProviderSupplier implements Supplier<ToolProvider> {

        @Override
        public ToolProvider get() {
            return new RatesToolProvider(true);
        }
    }
}
