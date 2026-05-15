package io.quarkiverse.langchain4j.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.ReturnBehavior;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RecordChatHistory;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.ToolBox;
import io.quarkiverse.langchain4j.test.streaming.StreamTestUtils;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Multi;

/**
 * Recording when the tool loop ends the turn: an immediate return in a streaming method and a loop that exceeds the
 * configured maximum of tool calling round trips.
 */
public class RecordChatHistoryToolLoopTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(LoopService.class, Tools.class, LoopingModelSupplier.class,
                            ImmediateStreamingModelSupplier.class, RecordingChatHistoryStore.class,
                            StreamTestUtils.class))
            .overrideConfigKey("quarkus.langchain4j.ai-service.max-tool-calling-round-trips", "2");

    @Inject
    LoopService service;

    @Inject
    RecordingChatHistoryStore recorder;

    @BeforeEach
    void cleanup() {
        recorder.clear();
    }

    @Test
    @ActivateRequestContext
    void streamingImmediateReturnEndsTheTurnWithoutAgentMessage() {
        List<String> tokens = service.immediate("go").collect().asList().await().atMost(Duration.ofSeconds(10));
        assertThat(tokens).isEmpty();

        assertThat(recorder.entries("user", "agent", "completed", "error"))
                .extracting(RecordingChatHistoryStore.Entry::type).containsExactly("user", "completed");
    }

    @Test
    @ActivateRequestContext
    void exceedingTheToolRoundTripsRecordsAFailure() {
        assertThatThrownBy(() -> service.looping("go")).isInstanceOf(RuntimeException.class);

        assertThat(recorder.entries("user", "agent", "completed", "error"))
                .extracting(RecordingChatHistoryStore.Entry::type).containsExactly("user", "error");
    }

    @RecordChatHistory
    @RegisterAiService(chatLanguageModelSupplier = LoopingModelSupplier.class, streamingChatLanguageModelSupplier = ImmediateStreamingModelSupplier.class, chatMemoryProviderSupplier = StreamTestUtils.FakeMemoryProviderSupplier.class)
    public interface LoopService {

        @ToolBox(Tools.class)
        String looping(@UserMessage String message);

        @ToolBox(Tools.class)
        Multi<String> immediate(@UserMessage String message);
    }

    @Singleton
    public static class Tools {

        @Tool
        public String processor() {
            return "42";
        }

        @Tool(returnBehavior = ReturnBehavior.IMMEDIATE)
        public String calculator() {
            return "42";
        }
    }

    private static ChatResponse toolRequest(String toolName) {
        return ChatResponse.builder()
                .aiMessage(new AiMessage("", List.of(ToolExecutionRequest.builder().id("t").name(toolName)
                        .arguments("{}").build())))
                .finishReason(FinishReason.TOOL_EXECUTION)
                .build();
    }

    public static class LoopingModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new ChatModel() {
                @Override
                public ChatResponse doChat(ChatRequest request) {
                    return toolRequest("processor");
                }
            };
        }
    }

    public static class ImmediateStreamingModelSupplier implements Supplier<StreamingChatModel> {
        @Override
        public StreamingChatModel get() {
            return new StreamingChatModel() {
                @Override
                public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
                    handler.onCompleteResponse(toolRequest("calculator"));
                }
            };
        }
    }
}
