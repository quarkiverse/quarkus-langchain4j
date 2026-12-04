package io.quarkiverse.langchain4j.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

import jakarta.enterprise.inject.spi.DeploymentException;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import io.quarkus.test.QuarkusExtensionTest;

class ToolDescriptionValidationTest {

    public static class ToolWithValueAndDescription {

        @Tool(name = "conflictingTool", value = "a", description = "b")
        public void toolCall() {
        }
    }

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(ToolWithValueAndDescription.class))
            .assertException(t -> {
                assertThat(t)
                        .isInstanceOf(DeploymentException.class)
                        .hasMessageContaining("Tool 'conflictingTool' has both 'value' and 'description' set in @Tool."
                                + " Use one or the other, but not both.");
            });

    @Test
    void test() {
        fail("Should not be called");
    }
}
