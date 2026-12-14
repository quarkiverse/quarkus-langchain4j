package io.quarkiverse.langchain4j.agentic.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Alternative;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.SequenceAgent;
import dev.langchain4j.agentic.scope.AgenticScopeKey;
import dev.langchain4j.agentic.scope.AgenticScopeStore;
import dev.langchain4j.agentic.scope.DefaultAgenticScope;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.V;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * With two {@link AgenticScopeStore} beans, the one selected with {@code @Alternative} and {@code @Priority} is set on
 * the declarative agents, and the build does not fail.
 */
public class AlternativeAgenticScopeStoreBeanTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(CountingStore.class, DefaultStore.class, SelectedStore.class, Workflow.class,
                            Step.class))
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.api-key", "whatever")
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true");

    public interface Workflow {

        @SequenceAgent(outputKey = "result", subAgents = Step.class)
        String process(@MemoryId String sessionId, @V("input") String input);
    }

    public static class Step {

        @Agent(description = "Processes the input", outputKey = "result")
        public static String process(@V("input") String input) {
            return "done: " + input;
        }
    }

    public static class CountingStore implements AgenticScopeStore {

        final AtomicInteger calls = new AtomicInteger();

        @Override
        public boolean save(AgenticScopeKey key, DefaultAgenticScope agenticScope) {
            calls.incrementAndGet();
            return true;
        }

        @Override
        public Optional<DefaultAgenticScope> load(AgenticScopeKey key) {
            calls.incrementAndGet();
            return Optional.empty();
        }

        @Override
        public boolean delete(AgenticScopeKey key) {
            calls.incrementAndGet();
            return true;
        }

        @Override
        public Set<AgenticScopeKey> getAllKeys() {
            return Set.of();
        }

        int callCount() {
            return calls.get();
        }
    }

    @ApplicationScoped
    public static class DefaultStore extends CountingStore {
    }

    @ApplicationScoped
    @Alternative
    @Priority(1)
    public static class SelectedStore extends CountingStore {
    }

    @Inject
    Workflow workflow;

    @Inject
    SelectedStore selected;

    @Inject
    DefaultStore other;

    @Test
    void selectedStoreIsSetOnTheAgent() {
        assertThat(workflow.process("session-1", "x")).isEqualTo("done: x");
        assertThat(selected.callCount()).isPositive();
        assertThat(other.callCount()).isZero();
    }
}
