package io.quarkiverse.langchain4j.agentic.deployment.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.AgenticScopeStoreSupplier;
import dev.langchain4j.agentic.scope.AgenticScopeStore;
import dev.langchain4j.agentic.scope.InMemoryAgenticScopeStore;
import dev.langchain4j.service.IllegalConfigurationException;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import io.quarkus.test.QuarkusExtensionTest;

public class AgenticScopeStoreSupplierOnLeafAgentTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class).addClass(CreativeWriter.class))
            .assertException(throwable -> assertThat(throwable)
                    .isInstanceOf(IllegalConfigurationException.class)
                    .hasMessageContaining("AgenticScopeStoreSupplier")
                    .hasMessageContaining("orchestrates no sub-agents"));

    public interface CreativeWriter {

        @UserMessage("Write a story about {{topic}}")
        @Agent(description = "Generates a story based on the given topic", outputKey = "story")
        String generateStory(@V("topic") String topic);

        @AgenticScopeStoreSupplier
        static AgenticScopeStore store() {
            return new InMemoryAgenticScopeStore();
        }
    }

    @Test
    void test() {
        fail("Should not be called");
    }
}
