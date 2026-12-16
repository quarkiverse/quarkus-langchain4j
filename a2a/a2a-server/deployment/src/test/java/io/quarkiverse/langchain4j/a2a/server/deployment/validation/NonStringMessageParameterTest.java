package io.quarkiverse.langchain4j.a2a.server.deployment.validation;

import static org.junit.jupiter.api.Assertions.fail;

import java.util.function.Consumer;

import jakarta.enterprise.inject.spi.DeploymentException;

import org.assertj.core.api.Assertions;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.a2a.server.ExposeA2AAgent;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * The client sends its message as text, so the parameter receiving it has to be a String.
 */
public class NonStringMessageParameterTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .withApplicationRoot(new Consumer<JavaArchive>() {
                @Override
                public void accept(JavaArchive jar) {
                    jar.addClasses(TestAgent.class, WeatherQuery.class);
                }
            })
            .assertException(new Consumer<Throwable>() {
                @Override
                public void accept(Throwable throwable) {
                    Assertions.assertThat(throwable)
                            .isInstanceOf(DeploymentException.class)
                            .hasMessageContaining(TestAgent.class.getName() + "#chat")
                            .hasMessageContaining("must be a String");
                }
            });

    @Test
    public void test() {
        fail("should never be called");
    }

    public record WeatherQuery(String city) {
    }

    @RegisterAiService
    @ExposeA2AAgent(skills = @ExposeA2AAgent.Skill(id = "weather_search", name = "Search weather", description = "Helps with weather", tags = "weather"))
    public interface TestAgent {

        String chat(WeatherQuery query);
    }
}
