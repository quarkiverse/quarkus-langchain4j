package io.quarkiverse.langchain4j.agentic.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Qualifier;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.AgenticScopeStoreSupplier;
import dev.langchain4j.agentic.declarative.SequenceAgent;
import dev.langchain4j.agentic.scope.AgenticScopeKey;
import dev.langchain4j.agentic.scope.AgenticScopeStore;
import dev.langchain4j.agentic.scope.InMemoryAgenticScopeStore;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.V;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * The store that an agent supplies takes precedence over the {@link AgenticScopeStore} bean, which the other agents keep
 * using.
 */
public class AgenticScopeStoreSupplierTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Audited.class, StoreProducer.class, SupplyingWorkflow.class,
                            PlainWorkflow.class, Step.class))
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.api-key", "whatever")
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true");

    @Qualifier
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ ElementType.METHOD, ElementType.FIELD, ElementType.PARAMETER })
    public @interface Audited {
    }

    public static class StoreProducer {

        @Produces
        @Singleton
        AgenticScopeStore defaultStore() {
            return new InMemoryAgenticScopeStore();
        }

        @Produces
        @Singleton
        @Audited
        AgenticScopeStore auditedStore() {
            return new InMemoryAgenticScopeStore();
        }
    }

    public interface SupplyingWorkflow {

        @SequenceAgent(outputKey = "result", subAgents = Step.class)
        String process(@MemoryId String sessionId, @V("input") String input);

        @AgenticScopeStoreSupplier
        static AgenticScopeStore store(@Audited AgenticScopeStore store) {
            return store;
        }
    }

    public interface PlainWorkflow {

        @SequenceAgent(outputKey = "result", subAgents = Step.class)
        String process(@MemoryId String sessionId, @V("input") String input);
    }

    public static class Step {

        @Agent(description = "Processes the input", outputKey = "result")
        public static String process(@V("input") String input) {
            return "done: " + input;
        }
    }

    @Inject
    SupplyingWorkflow supplyingWorkflow;

    @Inject
    PlainWorkflow plainWorkflow;

    @Inject
    AgenticScopeStore defaultStore;

    @Inject
    @Audited
    AgenticScopeStore auditedStore;

    @Test
    void suppliedStoreTakesPrecedenceOverTheBean() {
        supplyingWorkflow.process("supplied", "x");
        plainWorkflow.process("plain", "x");

        assertThat(auditedStore.getAllKeys()).extracting(AgenticScopeKey::memoryId).containsExactly("supplied");
        assertThat(defaultStore.getAllKeys()).extracting(AgenticScopeKey::memoryId).containsExactly("plain");
    }
}
