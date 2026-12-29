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
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.CreatedAware;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.ToolBox;
import io.quarkiverse.langchain4j.runtime.devui.ToolErrorLog;
import io.quarkus.test.QuarkusDevModeTest;
import io.smallrye.mutiny.Multi;

/**
 * The Dev UI footer log must list the failed tool executions of the AI Services that are not declared with
 * {@code @RegisterAiService} too, and of the failures of the tool calls that the model made without a tool being found
 * or with arguments that cannot be read. Each entry names the AI Service method that made the call.
 */
public class ToolErrorLogSourcesDevModeTest {

    @RegisterExtension
    static final QuarkusDevModeTest devModeTest = new QuarkusDevModeTest()
            .setArchiveProducer(new Supplier<JavaArchive>() {
                @Override
                public JavaArchive get() {
                    return ShrinkWrap.create(JavaArchive.class)
                            .addClasses(ToolErrorSourcesResource.class, DeclarativeAiService.class,
                                    ProgrammaticAiService.class, MyTools.class, DeclarativeChatModelSupplier.class,
                                    SourcesChatModel.class, StubToolCalls.class);
                }
            });

    @Test
    void failuresOfProgrammaticAndDeclarativeAiServicesAreListedWithTheirMethod() {
        given().queryParam("message", "boom").when().post("/tool-sources/programmatic").then().statusCode(200);
        given().queryParam("message", "ghost").when().post("/tool-sources/declarative").then().statusCode(200);
        given().queryParam("message", "add {\"a\":\"x\"}").when().post("/tool-sources/declarative").then()
                .statusCode(200);

        String[] entries = given().when().get("/tool-sources").then().statusCode(200)
                .extract().asString().split("\n");

        assertThat(entries).hasSize(3);
        assertThat(entries[0]).contains("ProgrammaticAiService#chat", "Tool 'boom' failed", "the tool blew up");
        assertThat(entries[1]).contains("DeclarativeAiService#chat", "Tool 'ghost' failed", "no such tool exists");
        assertThat(entries[2]).contains("DeclarativeAiService#chat", "Tool 'add' failed", "arguments: {\"a\":\"x\"}");
    }

    @Path("/tool-sources")
    public static class ToolErrorSourcesResource {

        @Inject
        DeclarativeAiService declarativeAiService;

        @Inject
        MyTools myTools;

        @Inject
        ToolErrorLog toolErrorLog;

        @POST
        @Path("/programmatic")
        public String programmatic(@QueryParam("message") String message) {
            ProgrammaticAiService service = AiServices.builder(ProgrammaticAiService.class)
                    .chatModel(new SourcesChatModel())
                    .tools(myTools)
                    .build();
            return answerOrFailure(() -> service.chat(message));
        }

        @POST
        @Path("/declarative")
        public String declarative(@QueryParam("message") String message) {
            return answerOrFailure(() -> declarativeAiService.chat(message));
        }

        @GET
        @Produces(MediaType.TEXT_PLAIN)
        public String replayed() {
            return String.join("\n", Multi.createFrom().publisher(toolErrorLog).select().first(3).collect().asList()
                    .await().atMost(Duration.ofSeconds(10)));
        }

        private static String answerOrFailure(Supplier<String> call) {
            try {
                return call.get();
            } catch (RuntimeException e) {
                return "failed: " + e.getMessage();
            }
        }
    }

    @RegisterAiService(chatLanguageModelSupplier = DeclarativeChatModelSupplier.class)
    public interface DeclarativeAiService {

        @ToolBox(MyTools.class)
        String chat(@UserMessage String message);
    }

    @CreatedAware
    public interface ProgrammaticAiService {

        String chat(String message);
    }

    @Singleton
    public static class MyTools {

        @Tool
        public String boom() {
            throw new IllegalStateException("the tool blew up");
        }

        @Tool
        public String add(int a) {
            return "sum " + a;
        }
    }

    public static class DeclarativeChatModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new SourcesChatModel();
        }
    }

    public static class SourcesChatModel implements ChatModel {

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            List<ChatMessage> messages = chatRequest.messages();
            if (messages.size() > 1) {
                return ChatResponse.builder()
                        .aiMessage(AiMessage.from("done"))
                        .tokenUsage(new TokenUsage(0, 0))
                        .finishReason(FinishReason.STOP)
                        .build();
            }
            return ChatResponse.builder()
                    .aiMessage(StubToolCalls.toolCall(StubToolCalls.requestedToolName(messages),
                            StubToolCalls.requestedArguments(messages)))
                    .tokenUsage(new TokenUsage(0, 0))
                    .finishReason(FinishReason.TOOL_EXECUTION)
                    .build();
        }
    }
}
