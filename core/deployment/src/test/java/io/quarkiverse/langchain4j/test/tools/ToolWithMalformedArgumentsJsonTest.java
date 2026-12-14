package io.quarkiverse.langchain4j.test.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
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
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.test.Lists;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * LLMs occasionally emit slightly malformed JSON for tool arguments: a trailing comma before the closing brace, or
 * the whole JSON object wrapped in a string (sometimes with the inner quotes escaped). Upstream's
 * {@code DefaultToolExecutor} (via {@code ToolArgumentsParser}, formerly {@code ToolExecutionRequestUtil}) retries
 * with a normalized string after a failed parse, so such calls still execute. The Quarkus executor must do the same
 * instead of failing the call with a {@code ToolArgumentsException}.
 */
public class ToolWithMalformedArgumentsJsonTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(MyAiService.class, MyTools.class,
                            MyChatModelSupplier.class, MyChatModel.class, Lists.class));

    @Inject
    MyAiService aiService;

    @Test
    @ActivateRequestContext
    void wellFormedArguments() {
        assertThat(aiService.chat("{\"city\":\"Brno\",\"days\":3}"))
                .isEqualTo("response: Brno/3");
    }

    @Test
    @ActivateRequestContext
    void trailingComma() {
        assertThat(aiService.chat("{\"city\":\"Brno\", \"days\": 3,}"))
                .isEqualTo("response: Brno/3");
    }

    @Test
    @ActivateRequestContext
    void trailingCommaDoesNotTouchCommasInsideStringValues() {
        // a regex stripping ",]" / ",}" would turn the value "A,]" into "A]"
        assertThat(aiService.chat("{\"city\":\"A,]\",\"days\":3,}"))
                .isEqualTo("response: A,]/3");
    }

    @Test
    @ActivateRequestContext
    void nullLiteralForToolWithoutArguments() {
        assertThat(aiService.chat("null"))
                .isEqualTo("response: pong");
    }

    @Test
    @ActivateRequestContext
    void objectWrappedInQuotes() {
        assertThat(aiService.chat("\"{\"city\":\"Brno\",\"days\":3}\""))
                .isEqualTo("response: Brno/3");
    }

    @Test
    @ActivateRequestContext
    void objectWrappedInQuotesWithEscapedInnerQuotes() {
        assertThat(aiService.chat("\"{\\\"city\\\":\\\"Brno\\\",\\\"days\\\":3}\""))
                .isEqualTo("response: Brno/3");
    }

    @RegisterAiService(chatLanguageModelSupplier = MyChatModelSupplier.class, tools = MyTools.class)
    public interface MyAiService {
        String chat(@UserMessage String rawToolArguments);
    }

    @ApplicationScoped
    public static class MyTools {

        @Tool
        public String forecast(String city, int days) {
            return city + "/" + days;
        }

        @Tool
        public String ping() {
            return "pong";
        }
    }

    public static class MyChatModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new MyChatModel();
        }
    }

    /**
     * Calls the {@code forecast} tool with the raw user message as the (possibly malformed) arguments string
     * (or the argument-less {@code ping} tool when the user message is the JSON literal {@code null}),
     * then echoes the tool result.
     */
    public static class MyChatModel implements ChatModel {
        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            List<ChatMessage> messages = chatRequest.messages();
            if (messages.size() == 1) {
                String rawArguments = ((dev.langchain4j.data.message.UserMessage) messages.get(0)).singleText();
                return ChatResponse.builder()
                        .aiMessage(new AiMessage("", List.of(
                                ToolExecutionRequest.builder()
                                        .id("call-1")
                                        .name("null".equals(rawArguments) ? "ping" : "forecast")
                                        .arguments(rawArguments)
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
