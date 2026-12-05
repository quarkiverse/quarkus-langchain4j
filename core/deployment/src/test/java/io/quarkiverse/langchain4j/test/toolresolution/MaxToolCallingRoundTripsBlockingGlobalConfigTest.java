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
 * The blocking AI service methods must honor the global
 * {@code quarkus.langchain4j.ai-service.max-tool-calling-round-trips} config key,
 * like the streaming and TokenStream paths do.
 *
 * @see <a href="https://github.com/quarkiverse/quarkus-langchain4j/issues/3330">#3330</a>
 */
public class MaxToolCallingRoundTripsBlockingGlobalConfigTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(PingTool.class, AlwaysCallsToolSupplier.class))
            .overrideConfigKey("quarkus.langchain4j.ai-service.max-tool-calling-round-trips", "2");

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

    @RegisterAiService(tools = PingTool.class, chatLanguageModelSupplier = AlwaysCallsToolSupplier.class)
    public interface BlockingAssistantWithGlobalConfig {
        String chat(String message);
    }

    public static class AlwaysCallsToolSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return chatModel;
        }
    }

    @ApplicationScoped
    public static class PingTool {
        static volatile int invocations = 0;

        @Tool("Does nothing.")
        public String ping() {
            invocations++;
            return "pong";
        }
    }

    @Inject
    BlockingAssistantWithGlobalConfig assistant;

    @Test
    @ActivateRequestContext
    public void testBlockingGlobalConfigRoundTripLimit() {
        PingTool.invocations = 0;
        roundTrips.set(0);

        Assertions.assertThatThrownBy(() -> assistant.chat("go"))
                .hasMessageContaining("exceeded");

        Assertions.assertThat(PingTool.invocations).isEqualTo(2);
    }
}
