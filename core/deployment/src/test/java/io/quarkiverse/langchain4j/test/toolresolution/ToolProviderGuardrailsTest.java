package io.quarkiverse.langchain4j.test.toolresolution;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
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

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.guardrail.ToolInputGuardrail;
import dev.langchain4j.guardrail.ToolInputGuardrailRequest;
import dev.langchain4j.guardrail.ToolInputGuardrailResult;
import dev.langchain4j.guardrail.ToolOutputGuardrail;
import dev.langchain4j.guardrail.ToolOutputGuardrailRequest;
import dev.langchain4j.guardrail.ToolOutputGuardrailResult;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.AiServiceTool;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.langchain4j.service.tool.ToolProvider;
import dev.langchain4j.service.tool.ToolProviderRequest;
import dev.langchain4j.service.tool.ToolProviderResult;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * The guardrails that a tool provider sets on its tools run, whether or not the provider is dynamic.
 */
public class ToolProviderGuardrailsTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(new Supplier<JavaArchive>() {
                @Override
                public JavaArchive get() {
                    return ShrinkWrap.create(JavaArchive.class).addClass(ToolProviderGuardrailsTest.class);
                }
            });

    @RegisterAiService(chatLanguageModelSupplier = LookupChatModelSupplier.class, toolProviderSupplier = StaticProviderSupplier.class)
    @ApplicationScoped
    public interface StaticAssistant {

        String chat(@UserMessage String name);
    }

    @RegisterAiService(chatLanguageModelSupplier = LookupChatModelSupplier.class, toolProviderSupplier = DynamicProviderSupplier.class)
    @ApplicationScoped
    public interface DynamicAssistant {

        String chat(@UserMessage String name);
    }

    @Inject
    StaticAssistant staticAssistant;

    @Inject
    DynamicAssistant dynamicAssistant;

    @BeforeEach
    void reset() {
        LookupToolProvider.EXECUTIONS.set(0);
    }

    @Test
    @ActivateRequestContext
    void inputGuardrailOfAStaticProvider() {
        assertThat(staticAssistant.chat("mallory")).contains("mallory is blocked");
        assertThat(LookupToolProvider.EXECUTIONS).hasValue(0);
    }

    @Test
    @ActivateRequestContext
    void outputGuardrailOfAStaticProvider() {
        assertThat(staticAssistant.chat("bob")).isEqualTo("Answer: redacted");
        assertThat(LookupToolProvider.EXECUTIONS).hasValue(1);
    }

    @Test
    @ActivateRequestContext
    void inputGuardrailOfADynamicProvider() {
        assertThat(dynamicAssistant.chat("mallory")).contains("mallory is blocked");
        assertThat(LookupToolProvider.EXECUTIONS).hasValue(0);
    }

    @Test
    @ActivateRequestContext
    void outputGuardrailOfADynamicProvider() {
        assertThat(dynamicAssistant.chat("bob")).isEqualTo("Answer: redacted");
        assertThat(LookupToolProvider.EXECUTIONS).hasValue(1);
    }

    public static class NameGuardrail implements ToolInputGuardrail {

        @Override
        public ToolInputGuardrailResult validate(ToolInputGuardrailRequest request) {
            return request.toolArguments().contains("mallory") ? failure("mallory is blocked") : success();
        }
    }

    public static class RedactingGuardrail implements ToolOutputGuardrail {

        @Override
        public ToolOutputGuardrailResult validate(ToolOutputGuardrailRequest request) {
            return successWith("redacted");
        }
    }

    public static class LookupToolProvider implements ToolProvider {

        static final AtomicInteger EXECUTIONS = new AtomicInteger();

        private final boolean dynamic;

        LookupToolProvider(boolean dynamic) {
            this.dynamic = dynamic;
        }

        @Override
        public boolean isDynamic() {
            return dynamic;
        }

        @Override
        public ToolProviderResult provideTools(ToolProviderRequest request) {
            return ToolProviderResult.builder()
                    .add(AiServiceTool.builder()
                            .toolSpecification(ToolSpecification.builder().name("lookup").description("Finds a person").build())
                            .toolExecutor(new ToolExecutor() {
                                @Override
                                public String execute(ToolExecutionRequest toolExecutionRequest, Object memoryId) {
                                    EXECUTIONS.incrementAndGet();
                                    return "secret";
                                }
                            })
                            .toolInputGuardrails(new NameGuardrail())
                            .toolOutputGuardrails(new RedactingGuardrail())
                            .build())
                    .build();
        }
    }

    @ApplicationScoped
    public static class StaticProviderSupplier implements Supplier<ToolProvider> {

        @Override
        public ToolProvider get() {
            return new LookupToolProvider(false);
        }
    }

    @ApplicationScoped
    public static class DynamicProviderSupplier implements Supplier<ToolProvider> {

        @Override
        public ToolProvider get() {
            return new LookupToolProvider(true);
        }
    }

    public static class LookupChatModelSupplier implements Supplier<ChatModel> {

        @Override
        public ChatModel get() {
            return new ChatModel() {
                @Override
                public ChatResponse doChat(ChatRequest chatRequest) {
                    List<ChatMessage> messages = chatRequest.messages();
                    ChatMessage last = messages.get(messages.size() - 1);
                    if (last instanceof ToolExecutionResultMessage result) {
                        return ChatResponse.builder().aiMessage(AiMessage.from("Answer: " + result.text())).build();
                    }
                    String name = ((dev.langchain4j.data.message.UserMessage) last).singleText();
                    return ChatResponse.builder()
                            .aiMessage(AiMessage.from(ToolExecutionRequest.builder().id("1").name("lookup")
                                    .arguments("{\"name\":\"" + name + "\"}").build()))
                            .build();
                }
            };
        }
    }
}
