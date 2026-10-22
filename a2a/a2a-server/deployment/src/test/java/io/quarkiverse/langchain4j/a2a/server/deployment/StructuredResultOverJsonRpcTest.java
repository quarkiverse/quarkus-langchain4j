package io.quarkiverse.langchain4j.a2a.server.deployment;

import static io.quarkiverse.langchain4j.a2a.server.deployment.JsonRpc.sendMessage;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import jakarta.inject.Inject;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.a2a.server.ExposeA2AAgent;
import io.quarkiverse.langchain4j.mockapi.MockModelServer;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A structured result must reach the client as a data part carrying its JSON form, which is the half of the
 * mapping that inspecting the Agent Card cannot show.
 */
public class StructuredResultOverJsonRpcTest {

    @RegisterExtension
    static final QuarkusExtensionTest test = new QuarkusExtensionTest().withApplicationRoot(jar -> jar
            .addClasses(JsonRpc.class, TestAgent.class, Forecast.class))
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.api-key", "whatever")
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideRuntimeConfigKey("quarkus.langchain4j.a2a.server.name", "Weather Agent")
            .overrideRuntimeConfigKey("a2a.authorization.required", "false");

    @Inject
    MockModelServer mock;

    public record Forecast(String city, int temperature) {
    }

    @RegisterAiService
    @ExposeA2AAgent(skills = @ExposeA2AAgent.Skill(id = "forecast", name = "Forecast", description = "Structured forecast", tags = "weather"))
    public interface TestAgent {

        Forecast chat(@UserMessage String question);
    }

    @Test
    public void testStructuredResultTravelsAsADataPart() {
        mock.chat().reply("{\"city\":\"LA\",\"temperature\":25}");

        sendMessage("weather in LA?").post()
                .body("error", nullValue())
                .body("result.task.artifacts[0].parts[0].data.city", equalTo("LA"))
                // the SDK parses JSON numbers into floats
                .body("result.task.artifacts[0].parts[0].data.temperature", equalTo(25.0f))
                .body("result.task.status.state", equalTo("TASK_STATE_COMPLETED"));
    }
}
