package io.quarkiverse.langchain4j.test.toolresolution;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.assertj.core.api.Assertions;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * When both config keys are set, an explicitly configured
 * {@code quarkus.langchain4j.ai-service.max-tool-calling-round-trips} takes precedence over the
 * deprecated {@code quarkus.langchain4j.ai-service.max-tool-executions}.
 */
public class MaxToolCallingRoundTripsPrecedenceBlockingGlobalConfigTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(PrecedencePingTool.class, AlwaysCallsToolPrecedenceSupplier.class))
            .overrideConfigKey("quarkus.langchain4j.ai-service.max-tool-calling-round-trips", "3")
            .overrideConfigKey("quarkus.langchain4j.ai-service.max-tool-executions", "2");

    static final AtomicInteger roundTrips = new AtomicInteger();

    static ChatModel chatModel = new ChatModel() {
        @Override
        public ChatResponse chat(ChatRequest chatRequest) {
            int current = roundTrips.incrementAndGet();
            TokenUsage usage = new TokenUsage(1, 1);
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from(ToolExecutionRequest.builder()
                            .id("call-" + current)
                            .name("ping")
                            .arguments("{}")
                            .build()))
                    .tokenUsage(usage)
                    .finishReason(FinishReason.TOOL_EXECUTION)
                    .build();
        }
    };

    @RegisterAiService(tools = PrecedencePingTool.class, chatLanguageModelSupplier = AlwaysCallsToolPrecedenceSupplier.class)
    public interface BlockingAssistantWithBothConfigs {
        String chat(String message);
    }

    public static class AlwaysCallsToolPrecedenceSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return chatModel;
        }
    }

    @ApplicationScoped
    public static class PrecedencePingTool {
        static volatile int invocations = 0;

        @Tool("Does nothing.")
        public String ping() {
            invocations++;
            return "pong";
        }
    }

    @Inject
    BlockingAssistantWithBothConfigs assistant;

    @Test
    @ActivateRequestContext
    public void testMaxToolCallingRoundTripsTakesPrecedenceOverDeprecatedKey() {
        PrecedencePingTool.invocations = 0;
        roundTrips.set(0);

        Assertions.assertThatThrownBy(() -> assistant.chat("go"))
                .hasMessageContaining("exceeded");

        Assertions.assertThat(PrecedencePingTool.invocations).isEqualTo(3);
    }
}
