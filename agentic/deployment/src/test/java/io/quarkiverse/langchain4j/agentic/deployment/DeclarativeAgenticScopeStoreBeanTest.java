package io.quarkiverse.langchain4j.agentic.deployment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.HumanInTheLoop;
import dev.langchain4j.agentic.declarative.SequenceAgent;
import dev.langchain4j.agentic.internal.AgenticScopeOwner;
import dev.langchain4j.agentic.internal.SuspendedResponse;
import dev.langchain4j.agentic.scope.AgenticScope;
import dev.langchain4j.agentic.scope.AgenticScopeAccess;
import dev.langchain4j.agentic.scope.AgenticScopeKey;
import dev.langchain4j.agentic.scope.AgenticScopeSerializer;
import dev.langchain4j.agentic.scope.AgenticScopeStore;
import dev.langchain4j.agentic.scope.AgenticSystemSuspendedException;
import dev.langchain4j.agentic.scope.DefaultAgenticScope;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.V;
import io.quarkus.arc.ClientProxy;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * The documented path: a declarative {@code @SequenceAgent} injected as a bean suspends on a human-in-the-loop step and
 * resumes from the {@link AgenticScopeStore} bean after losing its in-memory state.
 */
public class DeclarativeAgenticScopeStoreBeanTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(InMemoryJsonAgenticScopeStore.class, ApprovalWorkflow.class, DataProcessor.class,
                            HumanReviewer.class, ResultFinalizer.class))
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.api-key", "whatever")
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true");

    static final AtomicInteger processorRuns = new AtomicInteger();

    public interface ApprovalWorkflow extends AgenticScopeAccess {

        @SequenceAgent(outputKey = "finalResult", subAgents = {
                DataProcessor.class,
                HumanReviewer.class,
                ResultFinalizer.class })
        String process(@MemoryId String sessionId, @V("input") String input);
    }

    public static class DataProcessor {

        @Agent(description = "Processes the input", outputKey = "processedData")
        public static String process(@V("input") String input) {
            processorRuns.incrementAndGet();
            return "PROCESSED: " + input;
        }
    }

    public static class HumanReviewer {

        @HumanInTheLoop(description = "Asks a human to approve the processed data", outputKey = "approval")
        // the human answer arrives later, so the step returns a SuspendedResponse instead of the answer
        public static Object review(@V("processedData") String processedData) {
            return new SuspendedResponse<String>("human-review");
        }
    }

    public static class ResultFinalizer {

        @Agent(description = "Combines the processed data with the approval", outputKey = "finalResult")
        public static String finish(@V("processedData") String processedData, @V("approval") Object approval) {
            return processedData + " | " + approval;
        }
    }

    @ApplicationScoped
    public static class InMemoryJsonAgenticScopeStore implements AgenticScopeStore {

        final Map<AgenticScopeKey, String> scopes = new ConcurrentHashMap<>();

        @Override
        public boolean save(AgenticScopeKey key, DefaultAgenticScope agenticScope) {
            scopes.put(key, AgenticScopeSerializer.toJson(agenticScope));
            return true;
        }

        @Override
        public Optional<DefaultAgenticScope> load(AgenticScopeKey key) {
            return Optional.ofNullable(scopes.get(key)).map(AgenticScopeSerializer::fromJson);
        }

        @Override
        public boolean delete(AgenticScopeKey key) {
            return scopes.remove(key) != null;
        }

        @Override
        public Set<AgenticScopeKey> getAllKeys() {
            return Set.copyOf(scopes.keySet());
        }
    }

    @Inject
    ApprovalWorkflow workflow;

    @Inject
    InMemoryJsonAgenticScopeStore store;

    @Test
    void injectedWorkflowResumesFromStoreBean() {
        AgenticSystemSuspendedException suspended = assertThrows(AgenticSystemSuspendedException.class,
                () -> workflow.process("session-1", "raw data"));
        assertThat(suspended.scope().pendingResponseIds()).containsExactly("human-review");
        assertThat(store.getAllKeys()).isNotEmpty();

        // simulate a crash: the store is the only copy left
        ((AgenticScopeOwner) ClientProxy.unwrap(workflow)).registry().clearInMemory();

        AgenticScope recovered = workflow.getAgenticScope("session-1");
        assertThat(recovered.readState("processedData", "")).isEqualTo("PROCESSED: raw data");
        assertThat(recovered.completePendingResponse("human-review", "APPROVED")).isTrue();

        assertThat(workflow.process("session-1", "raw data")).isEqualTo("PROCESSED: raw data | APPROVED");
        assertThat(processorRuns.get()).isEqualTo(1);
    }
}
