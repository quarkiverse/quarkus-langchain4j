package io.quarkiverse.langchain4j.a2a.server.deployment;

import static io.quarkiverse.langchain4j.a2a.server.deployment.JsonRpc.WEATHER_QUESTION;
import static io.quarkiverse.langchain4j.a2a.server.deployment.JsonRpc.sendMessage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import java.util.List;

import jakarta.inject.Inject;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.a2a.server.ExposeA2AAgent;
import io.quarkiverse.langchain4j.mockapi.ChatRequestView.Message;
import io.quarkiverse.langchain4j.mockapi.MockModelServer;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Drives a real {@code SendMessage} call through the JSON-RPC transport, so the whole chain is exercised: the
 * generated executor reads the client's text, invokes the AI Service, and emits the answer as an artifact.
 */
public class SendMessageTest {

    @RegisterExtension
    static final QuarkusExtensionTest test = new QuarkusExtensionTest().withApplicationRoot(jar -> jar
            .addClasses(JsonRpc.class, TestAgent.class))
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.api-key", "whatever")
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideRuntimeConfigKey("quarkus.langchain4j.a2a.server.name", "Weather Agent")
            .overrideRuntimeConfigKey("a2a.authorization.required", "false");

    @Inject
    MockModelServer mock;

    @RegisterAiService
    @ExposeA2AAgent(skills = @ExposeA2AAgent.Skill(id = "weather_search", name = "Search weather", description = "Helps with weather", tags = "weather"))
    public interface TestAgent {

        @SystemMessage("You are a weather assistant.")
        String chat(@UserMessage String question);
    }

    /**
     * Both tests below drive a model call, and the one asserting on the request the model received expects a single
     * one in the log, so each of them starts from an empty log whichever order they run in.
     */
    @BeforeEach
    public void forgetEarlierRequests() {
        mock.reset();
    }

    @Test
    public void testTheAgentAnswersOverJsonRpc() {
        mock.chat().reply("It is sunny in LA.");

        sendMessage(WEATHER_QUESTION).post()
                .body("error", nullValue())
                .body("result", notNullValue())
                .body("result.task.artifacts[0].parts[0].text", equalTo("It is sunny in LA."))
                .body("result.task.status.state", equalTo("TASK_STATE_COMPLETED"));
    }

    /**
     * The text the client sent must reach the AI Service as the user message, which is what makes the parameter
     * mapping meaningful rather than incidental.
     */
    @Test
    public void testTheClientTextReachesTheModel() {
        mock.chat().reply("It is sunny in LA.");

        sendMessage(WEATHER_QUESTION).post();

        List<Message> messages = mock.chat().singleRequest().asChat().messages();
        Message last = messages.get(messages.size() - 1);
        assertThat(last.role()).isEqualTo("user");
        assertThat(last.text()).isEqualTo(WEATHER_QUESTION);
    }
}
