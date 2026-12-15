package io.quarkiverse.langchain4j.test.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.ToolExecutionResult;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.test.Lists;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A {@code @Tool} method may return a {@link CompletionStage} / {@link CompletableFuture}: the build accepts it (the
 * tool is treated as non-blocking, like one returning {@code Uni}), and upstream's {@code DefaultToolExecutor} waits for
 * the future and sends its value to the model. The Quarkus executor must do the same instead of JSON-serializing the
 * future object itself.
 */
public class ToolReturningCompletionStageTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(MyAiService.class, MyTools.class,
                            MyChatModelSupplier.class, MyChatModel.class, Lists.class));

    @Inject
    MyAiService aiService;

    @Test
    @ActivateRequestContext
    void completionStageOfStringIsResolvedBeforeBeingSentToTheModel() {
        Result<String> r = aiService.chat("stageTool");

        assertThat(r.content()).isEqualTo("response: stage-result-text");
        assertThat(r.toolExecutions()).hasSize(1);
        assertThat(r.toolExecutions().get(0).result()).isEqualTo("stage-result-text");
    }

    @Test
    @ActivateRequestContext
    void completableFutureOfPojoIsResolvedAndJsonEncoded() {
        Result<String> r = aiService.chat("futurePojoTool");

        assertThat(r.content()).isEqualTo("response: {\"city\":\"Brno\",\"temperature\":4}");
        assertThat(r.toolExecutions()).hasSize(1);
        assertThat(r.toolExecutions().get(0).result()).isEqualTo("{\"city\":\"Brno\",\"temperature\":4}");
    }

    @Test
    @ActivateRequestContext
    void completableFutureOfToolExecutionResultPassesThroughResultText() {
        Result<String> r = aiService.chat("futureTool");

        assertThat(r.content()).isEqualTo("response: future-result-text");
        assertThat(r.toolExecutions()).hasSize(1);
        assertThat(r.toolExecutions().get(0).result()).isEqualTo("future-result-text");
        assertThat(r.toolExecutions().get(0).resultObject()).isEqualTo("future-result-object");
    }

    @Test
    @ActivateRequestContext
    void failedCompletionStageReportsTheCauseNotTheCompletionException() {
        Result<String> r = aiService.chat("failingStageTool");

        // the default tool execution error handler sends the exception message to the model
        assertThat(r.content()).isEqualTo("response: stage boom");
    }

    @RegisterAiService(chatLanguageModelSupplier = MyChatModelSupplier.class, tools = MyTools.class)
    public interface MyAiService {
        Result<String> chat(@UserMessage String toolName);
    }

    public record Weather(String city, int temperature) {
    }

    @ApplicationScoped
    public static class MyTools {

        @Tool
        public CompletionStage<String> stageTool() {
            return CompletableFuture.supplyAsync(() -> "stage-result-text");
        }

        @Tool
        public CompletableFuture<Weather> futurePojoTool() {
            return CompletableFuture.supplyAsync(() -> new Weather("Brno", 4));
        }

        @Tool
        public CompletableFuture<ToolExecutionResult> futureTool() {
            return CompletableFuture.completedFuture(ToolExecutionResult.builder()
                    .resultText("future-result-text")
                    .result("future-result-object")
                    .build());
        }

        @Tool
        public CompletionStage<String> failingStageTool() {
            return CompletableFuture.supplyAsync(() -> {
                throw new IllegalStateException("stage boom");
            });
        }
    }

    public static class MyChatModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new MyChatModel();
        }
    }

    public static class MyChatModel implements ChatModel {
        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            List<ChatMessage> messages = chatRequest.messages();
            if (messages.size() == 1) {
                String toolName = ((dev.langchain4j.data.message.UserMessage) messages.get(0)).singleText();
                return ChatResponse.builder()
                        .aiMessage(new AiMessage("", List.of(
                                ToolExecutionRequest.builder()
                                        .id("tool-" + toolName)
                                        .name(toolName)
                                        .arguments("{}")
                                        .build())))
                        .tokenUsage(new TokenUsage(0, 0))
                        .finishReason(FinishReason.TOOL_EXECUTION)
                        .build();
            } else if (messages.size() == 3) {
                ToolExecutionResultMessage toolResult = (ToolExecutionResultMessage) Lists.last(messages);
                return ChatResponse.builder()
                        .aiMessage(AiMessage.from("response: " + toolResult.text()))
                        .finishReason(FinishReason.STOP)
                        .build();
            }
            throw new RuntimeException("Unexpected number of messages: " + messages.size());
        }
    }
}
