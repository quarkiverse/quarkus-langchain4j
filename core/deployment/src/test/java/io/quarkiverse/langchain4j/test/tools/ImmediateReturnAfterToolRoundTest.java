package io.quarkiverse.langchain4j.test.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.ReturnBehavior;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.ToolExecution;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.langchain4j.service.tool.ToolProvider;
import dev.langchain4j.service.tool.ToolProviderRequest;
import dev.langchain4j.service.tool.ToolProviderResult;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A tool with {@link ReturnBehavior#IMMEDIATE} ends the tool loop also when the model calls it after a round of
 * ordinary tools. Its value is then the one of the AI service method, whatever the tools of the earlier rounds returned.
 */
public class ImmediateReturnAfterToolRoundTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(DirectAssistant.class, ResultAssistant.class, DynamicAssistant.class, Tools.class,
                            DynamicToolProviderSupplier.class, ChatModelSupplier.class));

    @Inject
    DirectAssistant directAssistant;

    @Inject
    ResultAssistant resultAssistant;

    @Inject
    DynamicAssistant dynamicAssistant;

    @Test
    @ActivateRequestContext
    void directReturnTypeGetsTheValueOfTheImmediateTool() {
        assertThat(directAssistant.chat("book a table")).isEqualTo("booked");
    }

    @Test
    @ActivateRequestContext
    void directReturnTypeGetsTheValueOfAnImmediateToolAddedByADynamicProvider() {
        assertThat(dynamicAssistant.chat("book a table")).isEqualTo("booked");
    }

    @Test
    @ActivateRequestContext
    void resultListsTheToolExecutionsOfEveryRound() {
        Result<String> result = resultAssistant.chat("book a table");

        assertThat(result.content()).isNull();
        assertThat(result.finishReason()).isEqualTo(FinishReason.TOOL_EXECUTION);
        assertThat(result.toolExecutions()).hasSize(2);
        ToolExecution lookup = result.toolExecutions().get(0);
        assertThat(lookup.request().name()).isEqualTo("lookup");
        assertThat(lookup.result()).isEqualTo("found");
        ToolExecution book = result.toolExecutions().get(1);
        assertThat(book.request().name()).isEqualTo("book");
        assertThat(book.result()).isEqualTo("booked");
        // the response that requested the ordinary tool, then the one that requested the immediate tool
        assertThat(result.intermediateResponses()).hasSize(1);
        assertThat(result.intermediateResponses().get(0).aiMessage().toolExecutionRequests().get(0).name())
                .isEqualTo("lookup");
        assertThat(result.finalResponse().aiMessage().toolExecutionRequests().get(0).name()).isEqualTo("book");
    }

    @RegisterAiService(chatLanguageModelSupplier = ChatModelSupplier.class, tools = Tools.class)
    public interface DirectAssistant {
        String chat(@UserMessage String message);
    }

    @RegisterAiService(chatLanguageModelSupplier = ChatModelSupplier.class, tools = Tools.class)
    public interface ResultAssistant {
        Result<String> chat(@UserMessage String message);
    }

    @RegisterAiService(chatLanguageModelSupplier = ChatModelSupplier.class, toolProviderSupplier = DynamicToolProviderSupplier.class, chatMemoryProviderSupplier = RegisterAiService.NoChatMemoryProviderSupplier.class)
    public interface DynamicAssistant {
        String chat(@UserMessage String message);
    }

    @ApplicationScoped
    public static class Tools {

        @Tool
        public String lookup() {
            return "found";
        }

        @Tool(returnBehavior = ReturnBehavior.IMMEDIATE)
        public String book() {
            return "booked";
        }
    }

    /**
     * Provides the ordinary tool, and the immediate one only once the ordinary one was executed.
     */
    @Singleton
    public static class DynamicToolProviderSupplier implements Supplier<ToolProvider> {
        @Override
        public ToolProvider get() {
            return new ToolProvider() {
                @Override
                public ToolProviderResult provideTools(ToolProviderRequest request) {
                    ToolProviderResult.Builder result = ToolProviderResult.builder()
                            .add(ToolSpecification.builder().name("lookup").build(), new ValueToolExecutor("found"));
                    for (ChatMessage message : request.messages()) {
                        if (message instanceof ToolExecutionResultMessage toolResult
                                && toolResult.toolName().equals("lookup")) {
                            result.add(ToolSpecification.builder().name("book").build(), new ValueToolExecutor("booked"),
                                    ReturnBehavior.IMMEDIATE);
                            break;
                        }
                    }
                    return result.build();
                }

                @Override
                public boolean isDynamic() {
                    return true;
                }
            };
        }
    }

    /**
     * Reports the value as the object returned by the tool, as the executor of a {@code @Tool} method does.
     */
    private static class ValueToolExecutor implements ToolExecutor {

        private final String value;

        private ValueToolExecutor(String value) {
            this.value = value;
        }

        @Override
        public String execute(ToolExecutionRequest request, Object memoryId) {
            return value;
        }

        @Override
        public ToolExecutionResult executeWithContext(ToolExecutionRequest request, InvocationContext invocationContext) {
            return ToolExecutionResult.builder().result(value).resultText(value).build();
        }
    }

    public static class ChatModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new ChatModel() {
                @Override
                public ChatResponse doChat(ChatRequest chatRequest) {
                    List<ChatMessage> messages = chatRequest.messages();
                    ChatMessage last = messages.get(messages.size() - 1);
                    if (last instanceof ToolExecutionResultMessage toolResult) {
                        if (toolResult.toolName().equals("lookup")) {
                            return callTool("book");
                        }
                        throw new IllegalStateException("The result of the immediate tool was sent to the model");
                    }
                    return callTool("lookup");
                }
            };
        }
    }

    private static ChatResponse callTool(String name) {
        return ChatResponse.builder()
                .aiMessage(AiMessage.from(ToolExecutionRequest.builder().id(name + "-id").name(name).arguments("{}").build()))
                .finishReason(FinishReason.TOOL_EXECUTION)
                .build();
    }
}
