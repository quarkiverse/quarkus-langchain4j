package io.quarkiverse.langchain4j.a2a.server.deployment.validation;

import static org.junit.jupiter.api.Assertions.fail;

import java.util.function.Consumer;

import jakarta.enterprise.inject.spi.DeploymentException;

import org.assertj.core.api.Assertions;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.a2a.server.ExposeA2AAgent;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A skill id identifies one skill of the agent, so two skills sharing it cannot be told apart.
 */
public class DuplicateSkillIdTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .withApplicationRoot(new Consumer<JavaArchive>() {
                @Override
                public void accept(JavaArchive jar) {
                    jar.addClasses(TestAgent.class);
                }
            })
            .assertException(new Consumer<Throwable>() {
                @Override
                public void accept(Throwable throwable) {
                    Assertions.assertThat(throwable)
                            .isInstanceOf(DeploymentException.class)
                            .hasMessageContaining("'weather_search'")
                            .hasMessageContaining("more than one skill");
                }
            });

    @Test
    public void test() {
        fail("should never be called");
    }

    @RegisterAiService
    @ExposeA2AAgent(skills = {
            @ExposeA2AAgent.Skill(id = "weather_search", name = "Search weather", description = "Helps with weather", tags = "weather"),
            @ExposeA2AAgent.Skill(id = "weather_search", name = "Forecast", description = "Forecasts weather", tags = "forecast")
    })
    public interface TestAgent {

        String chat(@UserMessage String question);
    }
}
