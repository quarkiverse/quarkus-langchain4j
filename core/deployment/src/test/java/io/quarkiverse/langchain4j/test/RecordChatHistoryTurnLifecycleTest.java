package io.quarkiverse.langchain4j.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.ReturnBehavior;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.invocation.InvocationParameters;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RecordChatHistory;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

public class RecordChatHistoryTurnLifecycleTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(TurnService.class, ScriptedChatModelSupplier.class, ImmediateTools.class,
                            RecordingChatHistoryStore.class));

    @Inject
    TurnService service;

    @Inject
    RecordingChatHistoryStore recorder;

    @BeforeEach
    void cleanup() {
        recorder.clear();
    }

    @Test
    @ActivateRequestContext
    void syncFailureAfterUserMessageRecordsExactlyOneError() {
        assertThatThrownBy(() -> service.chat("fail")).isInstanceOf(RuntimeException.class);

        List<RecordingChatHistoryStore.Entry> entries = recorder.entries();
        assertThat(entries).extracting(RecordingChatHistoryStore.Entry::type).containsExactly("user", "error");
        assertThat(entries.get(0).message()).isEqualTo("fail");
        assertThat(entries.get(1).message()).isEmpty();
    }

    @Test
    @ActivateRequestContext
    void immediateReturnToolEndsTheTurnWithoutAgentMessage() {
        String result = service.chat("call-calculator");
        assertThat(result).isEqualTo("42");

        assertThat(recorder.entries()).extracting(RecordingChatHistoryStore.Entry::type)
                .containsExactly("user", "completed");
    }

    @Test
    @ActivateRequestContext
    void immediateReturnToolWithResultEndsTheTurnWithoutAgentMessage() {
        Result<String> result = service.chatResult("call-calculator");
        assertThat(result.toolExecutions()).hasSize(1);

        assertThat(recorder.entries()).extracting(RecordingChatHistoryStore.Entry::type)
                .containsExactly("user", "completed");
    }

    @Test
    @ActivateRequestContext
    void invocationParametersReachTheStore() {
        service.chatWithParameters("hello", InvocationParameters.from(Map.of("userId", "u-42")));

        RecordingChatHistoryStore.Entry user = recorder.entries("user").get(0);
        String userId = user.context().invocationParameters().get("userId");
        assertThat(userId).isEqualTo("u-42");
        RecordingChatHistoryStore.Entry completed = recorder.entries("completed").get(0);
        assertThat(completed.context().invocationId()).isEqualTo(user.context().invocationId());
    }

    @RecordChatHistory
    @RegisterAiService(chatLanguageModelSupplier = ScriptedChatModelSupplier.class, tools = ImmediateTools.class)
    interface TurnService {
        String chat(@UserMessage String message);

        Result<String> chatResult(@UserMessage String message);

        String chatWithParameters(@UserMessage String message, InvocationParameters parameters);
    }

    @ApplicationScoped
    public static class ImmediateTools {

        @Tool(returnBehavior = ReturnBehavior.IMMEDIATE)
        public String calculator() {
            return "42";
        }
    }

    public static class ScriptedChatModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new ScriptedChatModel();
        }
    }

    public static class ScriptedChatModel implements ChatModel {
        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            String text = chatRequest.messages().get(0).toString();
            if (text.contains("fail")) {
                throw new RuntimeException("boom");
            }
            if (text.contains("call-calculator")) {
                return ChatResponse.builder()
                        .aiMessage(new AiMessage("", List.of(ToolExecutionRequest.builder().name("calculator").build())))
                        .finishReason(FinishReason.TOOL_EXECUTION)
                        .build();
            }
            return ChatResponse.builder().aiMessage(new AiMessage("ok")).build();
        }
    }
}
