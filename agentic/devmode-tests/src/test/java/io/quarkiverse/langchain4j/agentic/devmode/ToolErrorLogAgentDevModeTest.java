package io.quarkiverse.langchain4j.agentic.devmode;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.ChatModelSupplier;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import io.quarkiverse.langchain4j.ToolBox;
import io.quarkiverse.langchain4j.runtime.devui.ToolErrorLog;
import io.quarkus.test.QuarkusDevModeTest;
import io.smallrye.mutiny.Multi;

/**
 * The Dev UI footer log must list the failed tool executions of an agent, which runs in an AI Service that is not
 * declared with {@code @RegisterAiService}, and name the agent method that made the call.
 */
public class ToolErrorLogAgentDevModeTest {

    static final int HTTP_PORT = findAvailablePort();

    @RegisterExtension
    static final QuarkusDevModeTest devModeTest = new QuarkusDevModeTest()
            .setArchiveProducer(
                    () -> ShrinkWrap.create(JavaArchive.class)
                            .addClasses(ToolErrorAgentResource.class, ToolFailingWriter.class, FailingWordCounter.class,
                                    ScriptedChatModel.class)
                            .addAsResource(new StringAsset(String.join("\n",
                                    "quarkus.http.port=" + HTTP_PORT,
                                    "quarkus.langchain4j.mock-api.enabled=true",
                                    "quarkus.langchain4j.openai.api-key=whatever")),
                                    "application.properties"));

    @Test
    void failedToolOfAnAgentIsListedWithTheAgentMethod() {
        assertThat(get("/tool-errors-agent/run?topic=dragons")).contains("Once upon a time dragons");

        String entry = get("/tool-errors-agent/log");

        assertThat(entry).contains("ToolFailingWriter#generateStory", "Tool 'countWords' failed", "counting failed");
    }

    private static String get(String path) {
        return given()
                .port(HTTP_PORT)
                .get(path)
                .then()
                .statusCode(200)
                .extract()
                .asString();
    }

    private static int findAvailablePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException("Unable to find an available HTTP port for dev mode test", e);
        }
    }

    @Path("/tool-errors-agent")
    public static class ToolErrorAgentResource {

        @Inject
        ToolFailingWriter writer;

        @Inject
        ToolErrorLog toolErrorLog;

        @GET
        @Path("/run")
        @Produces(MediaType.TEXT_PLAIN)
        public String run(@QueryParam("topic") String topic) {
            return writer.generateStory(topic);
        }

        @GET
        @Path("/log")
        @Produces(MediaType.TEXT_PLAIN)
        public String log() {
            return Multi.createFrom().publisher(toolErrorLog).select().first(1).collect().asList()
                    .await().atMost(Duration.ofSeconds(10)).get(0);
        }
    }

    public interface ToolFailingWriter {

        @UserMessage("{{topic}}")
        @Agent(description = "Generate a story based on the given topic", outputKey = "story")
        @ToolBox(FailingWordCounter.class)
        String generateStory(@V("topic") String topic);

        @ChatModelSupplier
        static ChatModel chatModel() {
            return new ScriptedChatModel("writer");
        }
    }

    @Singleton
    public static class FailingWordCounter {

        @Tool("Counts the words of a text")
        public int countWords(String text) {
            throw new IllegalStateException("counting failed");
        }
    }
}
