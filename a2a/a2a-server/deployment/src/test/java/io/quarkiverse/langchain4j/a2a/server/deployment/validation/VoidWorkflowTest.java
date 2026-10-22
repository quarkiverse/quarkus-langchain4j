package io.quarkiverse.langchain4j.a2a.server.deployment.validation;

import static org.junit.jupiter.api.Assertions.fail;

import jakarta.enterprise.inject.spi.DeploymentException;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.SequenceAgent;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.a2a.server.ExposeA2AAgent;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * The return value of the exposed method is what reaches the client as an artifact, so a method that returns
 * nothing has nothing to serve. The core extension already rejects a {@code void} AI Service, but not a
 * {@code void} agentic workflow.
 */
public class VoidWorkflowTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(StoryWriter.class, StoryCreator.class))
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.api-key", "whatever")
            .assertException(throwable -> Assertions.assertThat(throwable)
                    .isInstanceOf(DeploymentException.class)
                    .hasMessageContaining("returns void"));

    @Test
    public void test() {
        fail("should never be called");
    }

    @RegisterAiService
    public interface StoryWriter {

        @Agent(description = "Write a story about a topic", outputKey = "story")
        String write(@V("topic") @UserMessage String topic);
    }

    @ExposeA2AAgent(skills = @ExposeA2AAgent.Skill(id = "write_story", name = "Write a story", description = "Writes a story", tags = "writing"))
    public interface StoryCreator {

        @SequenceAgent(outputKey = "story", subAgents = StoryWriter.class)
        void create(@V("topic") String topic);
    }
}
