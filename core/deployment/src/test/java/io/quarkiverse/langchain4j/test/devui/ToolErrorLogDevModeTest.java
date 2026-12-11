package io.quarkiverse.langchain4j.test.devui;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.ToolBox;
import io.quarkiverse.langchain4j.runtime.devui.ToolErrorLog;
import io.quarkus.test.QuarkusDevModeTest;
import io.smallrye.mutiny.Multi;

/**
 * The Dev UI footer log must list the tool executions that failed, whether the AI service is blocking or streaming,
 * and must replay them to a subscriber that connects afterwards. Executions that succeeded must not appear in it.
 */
public class ToolErrorLogDevModeTest {

    @RegisterExtension
    static final QuarkusDevModeTest devModeTest = new QuarkusDevModeTest()
            .setArchiveProducer(new Supplier<JavaArchive>() {
                @Override
                public JavaArchive get() {
                    return ShrinkWrap.create(JavaArchive.class)
                            .addClasses(ToolErrorsResource.class, BlockingAiService.class, StreamingAiService.class,
                                    MyTools.class,
                                    MyChatModelSupplier.class, MyChatModel.class, MyStreamingChatModelSupplier.class,
                                    MyStreamingChatModel.class, MyMemoryProviderSupplier.class, MyMemoryProvider.class,
                                    StubToolCalls.class);
                }
            });

    @Test
    void failedToolExecutionsAreReplayedToALateSubscriber() {
        given().queryParam("tool", "ok").when().post("/tool-errors/blocking").then().statusCode(200);
        given().queryParam("tool", "boom").when().post("/tool-errors/blocking").then().statusCode(200);
        given().queryParam("tool", "ok").when().post("/tool-errors/streaming").then().statusCode(200);
        given().queryParam("tool", "boom").when().post("/tool-errors/streaming").then().statusCode(200);

        String[] entries = given().when().get("/tool-errors").then().statusCode(200)
                .extract().asString().split("\n");

        assertThat(entries).hasSize(2);
        assertThat(entries[0]).contains(" ERROR ", "BlockingAiService#chat", "Tool 'boom' failed", "the tool blew up");
        assertThat(entries[1]).contains(" ERROR ", "StreamingAiService#chat", "Tool 'boom' failed");
    }

    @Path("/tool-errors")
    public static class ToolErrorsResource {

        @Inject
        BlockingAiService blockingAiService;

        @Inject
        StreamingAiService streamingAiService;

        @Inject
        ToolErrorLog toolErrorLog;

        @POST
        @Path("/blocking")
        public String blocking(@QueryParam("tool") String tool) {
            return blockingAiService.chat(tool);
        }

        @POST
        @Path("/streaming")
        public String streaming(@QueryParam("tool") String tool) {
            return String.join("", streamingAiService.chat(tool).collect().asList().await().atMost(Duration.ofSeconds(10)));
        }

        @GET
        @Produces(MediaType.TEXT_PLAIN)
        public String replayed() {
            return String.join("\n", Multi.createFrom().publisher(toolErrorLog).select().first(2).collect().asList()
                    .await().atMost(Duration.ofSeconds(10)));
        }
    }

    @RegisterAiService(chatLanguageModelSupplier = MyChatModelSupplier.class)
    public interface BlockingAiService {

        @ToolBox(MyTools.class)
        String chat(@UserMessage String message);
    }

    @RegisterAiService(streamingChatLanguageModelSupplier = MyStreamingChatModelSupplier.class, chatMemoryProviderSupplier = MyMemoryProviderSupplier.class)
    public interface StreamingAiService {

        @ToolBox(MyTools.class)
        Multi<String> chat(@UserMessage String message);
    }

    @Singleton
    public static class MyTools {

        @Tool
        public String ok() {
            return "all good";
        }

        @Tool
        public String boom() {
            throw new IllegalStateException("the tool blew up");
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
                return ChatResponse.builder()
                        .aiMessage(StubToolCalls.toolCall(StubToolCalls.requestedToolName(messages)))
                        .tokenUsage(new TokenUsage(0, 0))
                        .finishReason(FinishReason.TOOL_EXECUTION)
                        .build();
            }
            ToolExecutionResultMessage toolResult = (ToolExecutionResultMessage) messages.get(2);
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from("the tool said: " + toolResult.text()))
                    .tokenUsage(new TokenUsage(0, 0))
                    .finishReason(FinishReason.STOP)
                    .build();
        }
    }

    public static class MyStreamingChatModelSupplier implements Supplier<StreamingChatModel> {
        @Override
        public StreamingChatModel get() {
            return new MyStreamingChatModel();
        }
    }

    public static class MyStreamingChatModel implements StreamingChatModel {

        @Override
        public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
            List<ChatMessage> messages = chatRequest.messages();
            if (messages.size() == 1) {
                handler.onCompleteResponse(ChatResponse.builder()
                        .aiMessage(StubToolCalls.toolCall(StubToolCalls.requestedToolName(messages)))
                        .tokenUsage(new TokenUsage(0, 0))
                        .finishReason(FinishReason.TOOL_EXECUTION)
                        .build());
                return;
            }
            ToolExecutionResultMessage toolResult = (ToolExecutionResultMessage) messages.get(2);
            String answer = "the tool said: " + toolResult.text();
            handler.onPartialResponse(answer);
            handler.onCompleteResponse(ChatResponse.builder()
                    .aiMessage(AiMessage.from(answer))
                    .tokenUsage(new TokenUsage(0, 0))
                    .finishReason(FinishReason.STOP)
                    .build());
        }
    }

    public static class MyMemoryProviderSupplier implements Supplier<ChatMemoryProvider> {
        @Override
        public ChatMemoryProvider get() {
            return new MyMemoryProvider();
        }
    }

    public static class MyMemoryProvider implements ChatMemoryProvider {
        @Override
        public ChatMemory get(Object memoryId) {
            return MessageWindowChatMemory.withMaxMessages(10);
        }
    }
}
