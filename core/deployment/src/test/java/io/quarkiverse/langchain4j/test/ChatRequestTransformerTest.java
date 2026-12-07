package io.quarkiverse.langchain4j.test;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;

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
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Multi;

/**
 * {@code AiServices.chatRequestTransformer(...)} must be applied to <em>every</em> request an AI service sends to
 * the model, as upstream does: the first request and each tool-calling round trip, for blocking and streaming
 * methods alike.
 */
public class ChatRequestTransformerTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, StreamingAssistant.class, TokenStreamAssistant.class, Tools.class,
                            ModelSupplier.class, StreamingModelSupplier.class, MemoryProviderSupplier.class));

    static final String TRANSFORMED_MODEL_NAME = "transformed-model";

    static final List<ChatRequest> REQUESTS = new CopyOnWriteArrayList<>();
    static final List<Object> MEMORY_IDS = new CopyOnWriteArrayList<>();

    /**
     * Routes every request to another model name. The stub models below record what they actually receive.
     */
    static final BiFunction<ChatRequest, Object, ChatRequest> TRANSFORMER = (request, memoryId) -> {
        MEMORY_IDS.add(memoryId);
        return ChatRequest.builder()
                .messages(request.messages())
                .parameters(request.parameters().overrideWith(
                        ChatRequestParameters.builder().modelName(TRANSFORMED_MODEL_NAME).build()))
                .build();
    };

    // Registered declaratively only so that the build knows the interfaces; the tests build them programmatically.
    @RegisterAiService(chatLanguageModelSupplier = ModelSupplier.class, tools = Tools.class, chatMemoryProviderSupplier = MemoryProviderSupplier.class)
    public interface Assistant {
        String chat(@MemoryId String memoryId, @UserMessage String message);
    }

    @RegisterAiService(streamingChatLanguageModelSupplier = StreamingModelSupplier.class, tools = Tools.class, chatMemoryProviderSupplier = MemoryProviderSupplier.class)
    public interface StreamingAssistant {
        Multi<String> chat(@MemoryId String memoryId, @UserMessage String message);
    }

    @RegisterAiService(streamingChatLanguageModelSupplier = StreamingModelSupplier.class, tools = Tools.class, chatMemoryProviderSupplier = MemoryProviderSupplier.class)
    public interface TokenStreamAssistant {
        TokenStream chat(@MemoryId String memoryId, @UserMessage String message);
    }

    public static class ModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new RecordingChatModel();
        }
    }

    public static class StreamingModelSupplier implements Supplier<StreamingChatModel> {
        @Override
        public StreamingChatModel get() {
            return new RecordingStreamingChatModel();
        }
    }

    public static class MemoryProviderSupplier implements Supplier<ChatMemoryProvider> {
        @Override
        public ChatMemoryProvider get() {
            return memoryId -> MessageWindowChatMemory.withMaxMessages(10);
        }
    }

    @ApplicationScoped
    public static class Tools {
        @Tool
        public String time() {
            return "noon";
        }
    }

    @BeforeEach
    void reset() {
        REQUESTS.clear();
        MEMORY_IDS.clear();
    }

    @Test
    @ActivateRequestContext
    void blockingMethodAppliesTransformerToEveryRequest() {
        Assistant assistant = AiServices.builder(Assistant.class)
                .chatModel(new RecordingChatModel())
                .tools(new Tools())
                .chatRequestTransformer(TRANSFORMER)
                .build();

        String answer = assistant.chat("memory-1", "What time is it?");

        assertThat(answer).isEqualTo("It is noon");
        assertThat(REQUESTS).hasSize(2);
        assertThat(REQUESTS).allSatisfy(request -> assertThat(request.parameters().modelName())
                .isEqualTo(TRANSFORMED_MODEL_NAME));
        assertThat(MEMORY_IDS).containsExactly("memory-1", "memory-1");
    }

    @Test
    @ActivateRequestContext
    void streamingMethodAppliesTransformerToEveryRequest() {
        StreamingAssistant assistant = AiServices.builder(StreamingAssistant.class)
                .streamingChatModel(new RecordingStreamingChatModel())
                .tools(new Tools())
                .chatRequestTransformer(TRANSFORMER)
                .build();

        List<String> tokens = assistant.chat("memory-2", "What time is it?")
                .collect().asList()
                .await().atMost(Duration.ofSeconds(10));

        assertThat(String.join("", tokens)).isEqualTo("It is noon");
        assertThat(REQUESTS).hasSize(2);
        assertThat(REQUESTS).allSatisfy(request -> assertThat(request.parameters().modelName())
                .isEqualTo(TRANSFORMED_MODEL_NAME));
        assertThat(MEMORY_IDS).containsExactly("memory-2", "memory-2");
    }

    @Test
    @ActivateRequestContext
    void tokenStreamMethodAppliesTransformerToEveryRequest() throws Exception {
        TokenStreamAssistant assistant = AiServices.builder(TokenStreamAssistant.class)
                .streamingChatModel(new RecordingStreamingChatModel())
                .tools(new Tools())
                .chatRequestTransformer(TRANSFORMER)
                .build();

        StringBuilder streamed = new StringBuilder();
        CompletableFuture<String> answer = new CompletableFuture<>();
        assistant.chat("memory-3", "What time is it?")
                .onPartialResponse(new Consumer<String>() {
                    @Override
                    public void accept(String token) {
                        streamed.append(token);
                    }
                })
                .onCompleteResponse(new Consumer<ChatResponse>() {
                    @Override
                    public void accept(ChatResponse response) {
                        answer.complete(streamed.toString());
                    }
                })
                .onError(new Consumer<Throwable>() {
                    @Override
                    public void accept(Throwable error) {
                        answer.completeExceptionally(error);
                    }
                })
                .start();

        assertThat(answer.get(10, TimeUnit.SECONDS)).isEqualTo("It is noon");
        assertThat(REQUESTS).hasSize(2);
        assertThat(REQUESTS).allSatisfy(request -> assertThat(request.parameters().modelName())
                .isEqualTo(TRANSFORMED_MODEL_NAME));
        assertThat(MEMORY_IDS).containsExactly("memory-3", "memory-3");
    }

    /**
     * First call: ask for the {@code time} tool. Second call (the tool result is the last message): answer.
     */
    static ChatResponse respond(ChatRequest request) {
        REQUESTS.add(request);
        List<ChatMessage> messages = request.messages();
        if (messages.get(messages.size() - 1) instanceof ToolExecutionResultMessage) {
            return ChatResponse.builder().aiMessage(AiMessage.from("It is noon")).build();
        }
        return ChatResponse.builder()
                .aiMessage(AiMessage.from(ToolExecutionRequest.builder()
                        .id("call-1")
                        .name("time")
                        .arguments("{}")
                        .build()))
                .build();
    }

    static class RecordingChatModel implements ChatModel {
        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            return respond(chatRequest);
        }
    }

    static class RecordingStreamingChatModel implements StreamingChatModel {
        @Override
        public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
            ChatResponse response = respond(chatRequest);
            if (!response.aiMessage().hasToolExecutionRequests()) {
                handler.onPartialResponse("It is ");
                handler.onPartialResponse("noon");
            }
            handler.onCompleteResponse(response);
        }
    }
}
