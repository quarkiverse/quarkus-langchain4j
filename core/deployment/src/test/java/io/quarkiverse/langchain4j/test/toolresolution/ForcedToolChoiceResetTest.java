package io.quarkiverse.langchain4j.test.toolresolution;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.request.ToolChoice;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.service.TokenStream;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Multi;

/**
 * When the model forces tool calls by default, the requests that follow a round of tools ask for
 * {@link ToolChoice#AUTO}, so that the model can give its final response, unless the AI service sets
 * {@link RegisterAiService#allowContinuousForcedToolCalling()}.
 */
public class ForcedToolChoiceResetTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, ForcingAssistant.class, StreamingAssistant.class, Tools.class,
                            ModelSupplier.class, StreamingModelSupplier.class));

    static final List<ToolChoice> toolChoices = new CopyOnWriteArrayList<>();

    @Inject
    Assistant assistant;

    @Inject
    ForcingAssistant forcingAssistant;

    @Inject
    StreamingAssistant streamingAssistant;

    @BeforeEach
    void reset() {
        toolChoices.clear();
    }

    @Test
    @ActivateRequestContext
    void blockingMethodResetsToolChoiceAfterTools() {
        assertThat(assistant.chat("hello")).isEqualTo("done");

        assertThat(toolChoices).containsExactly(ToolChoice.REQUIRED, ToolChoice.AUTO);
    }

    @Test
    @ActivateRequestContext
    void toolChoiceIsKeptWhenContinuousForcedToolCallingIsAllowed() {
        assertThat(forcingAssistant.chat("hello")).isEqualTo("done");

        assertThat(toolChoices).containsExactly(ToolChoice.REQUIRED, ToolChoice.REQUIRED);
    }

    @Test
    @ActivateRequestContext
    void multiMethodResetsToolChoiceAfterTools() {
        List<String> tokens = streamingAssistant.multi("hello").collect().asList().await().atMost(Duration.ofSeconds(30));

        assertThat(String.join("", tokens)).isEqualTo("done");
        assertThat(toolChoices).containsExactly(ToolChoice.REQUIRED, ToolChoice.AUTO);
    }

    @Test
    @ActivateRequestContext
    void tokenStreamMethodResetsToolChoiceAfterTools() throws Exception {
        CompletableFuture<ChatResponse> completion = new CompletableFuture<>();
        streamingAssistant.tokenStream("hello")
                .onPartialResponse(new Consumer<String>() {
                    @Override
                    public void accept(String token) {
                    }
                })
                .onCompleteResponse(new Consumer<ChatResponse>() {
                    @Override
                    public void accept(ChatResponse response) {
                        completion.complete(response);
                    }
                })
                .onError(new Consumer<Throwable>() {
                    @Override
                    public void accept(Throwable error) {
                        completion.completeExceptionally(error);
                    }
                })
                .start();

        assertThat(completion.get(30, TimeUnit.SECONDS).aiMessage().text()).isEqualTo("done");
        assertThat(toolChoices).containsExactly(ToolChoice.REQUIRED, ToolChoice.AUTO);
    }

    @RegisterAiService(chatLanguageModelSupplier = ModelSupplier.class, tools = Tools.class)
    public interface Assistant {
        String chat(String message);
    }

    @RegisterAiService(chatLanguageModelSupplier = ModelSupplier.class, tools = Tools.class, allowContinuousForcedToolCalling = true)
    public interface ForcingAssistant {
        String chat(String message);
    }

    @RegisterAiService(streamingChatLanguageModelSupplier = StreamingModelSupplier.class, tools = Tools.class)
    public interface StreamingAssistant {

        Multi<String> multi(String message);

        TokenStream tokenStream(String message);
    }

    @ApplicationScoped
    public static class Tools {

        @Tool
        public String lookup() {
            return "found";
        }
    }

    private static final ChatRequestParameters FORCED_TOOL_CALLS = ChatRequestParameters.builder()
            .toolChoice(ToolChoice.REQUIRED)
            .build();

    /**
     * Records the tool choice of the request, which is the default of the model unless the request has its own. It then
     * calls the tool, and answers once it has its result.
     */
    private static ChatResponse respond(ChatRequest chatRequest) {
        toolChoices.add(chatRequest.parameters().toolChoice());
        List<ChatMessage> messages = chatRequest.messages();
        if (messages.get(messages.size() - 1) instanceof ToolExecutionResultMessage) {
            return ChatResponse.builder().aiMessage(AiMessage.from("done")).build();
        }
        return ChatResponse.builder()
                .aiMessage(AiMessage.from(
                        ToolExecutionRequest.builder().id("lookup-id").name("lookup").arguments("{}").build()))
                .build();
    }

    public static class ModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new ChatModel() {
                @Override
                public ChatRequestParameters defaultRequestParameters() {
                    return FORCED_TOOL_CALLS;
                }

                @Override
                public ChatResponse doChat(ChatRequest chatRequest) {
                    return respond(chatRequest);
                }
            };
        }
    }

    public static class StreamingModelSupplier implements Supplier<StreamingChatModel> {
        @Override
        public StreamingChatModel get() {
            return new StreamingChatModel() {
                @Override
                public ChatRequestParameters defaultRequestParameters() {
                    return FORCED_TOOL_CALLS;
                }

                @Override
                public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
                    ChatResponse response = respond(chatRequest);
                    if (response.aiMessage().text() != null) {
                        handler.onPartialResponse(response.aiMessage().text());
                    }
                    handler.onCompleteResponse(response);
                }
            };
        }
    }
}
