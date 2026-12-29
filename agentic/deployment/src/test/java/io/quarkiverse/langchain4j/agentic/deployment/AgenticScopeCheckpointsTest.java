package io.quarkiverse.langchain4j.agentic.deployment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.concurrent.atomic.AtomicInteger;

import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.HumanInTheLoop;
import dev.langchain4j.agentic.declarative.SequenceAgent;
import dev.langchain4j.agentic.internal.SuspendedResponse;
import dev.langchain4j.agentic.scope.AgenticScope;
import dev.langchain4j.agentic.scope.AgenticScopeAccess;
import dev.langchain4j.agentic.scope.AgenticScopeCheckpoint;
import dev.langchain4j.agentic.scope.AgenticScopeStore;
import dev.langchain4j.agentic.scope.AgenticSystemSuspendedException;
import dev.langchain4j.agentic.scope.InMemoryAgenticScopeStore;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.V;
import io.quarkus.test.QuarkusExtensionTest;
import testdomain.Order;

/**
 * An {@code AgenticScopeCheckpointStore} bean gives the scopes of the declarative agents a history, which can be rolled
 * back and forked.
 */
public class AgenticScopeCheckpointsTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(StoreProducer.class, OrderWorkflow.class, Order.class, Assessor.class, Manager.class,
                            Clerk.class))
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.api-key", "whatever")
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true");

    static final AtomicInteger assessments = new AtomicInteger();

    public interface OrderWorkflow extends AgenticScopeAccess {

        @SequenceAgent(outputKey = "letter", subAgents = { Assessor.class, Manager.class, Clerk.class })
        String process(@MemoryId String orderId, @V("order") Order order);
    }

    public static class Assessor {

        @Agent(description = "Assesses the order", outputKey = "assessment")
        public static String assess(@V("order") Order order) {
            assessments.incrementAndGet();
            return order.quantity + " x " + order.product;
        }
    }

    public static class Manager {

        @HumanInTheLoop(description = "Asks a manager whether the order is approved", outputKey = "decision")
        public static Object decide(@V("assessment") String assessment) {
            return new SuspendedResponse<String>("decision-of-the-manager");
        }
    }

    public static class Clerk {

        @Agent(description = "Writes the letter to the customer", outputKey = "letter")
        public static String write(@V("assessment") String assessment, @V("decision") Object decision) {
            return assessment + ": " + decision;
        }
    }

    public static class StoreProducer {

        @Produces
        @Singleton
        AgenticScopeStore store() {
            return new InMemoryAgenticScopeStore();
        }
    }

    private static final Order ORDER = new Order("ORD-1", "chair", 200);

    @Inject
    OrderWorkflow workflow;

    @BeforeEach
    void resetAssessments() {
        assessments.set(0);
    }

    @Test
    void rollbackTakesTheDecisionAgain() {
        AgenticScope scope = suspend("rolled-back");
        assertThat(decide(scope, "rolled-back", "approved")).isEqualTo("200 x chair: approved");

        scope.rollback(suspension(scope).id());

        assertThat(scope.pendingResponseIds()).containsExactly("decision-of-the-manager");
        assertThat(decide(scope, "rolled-back", "rejected")).isEqualTo("200 x chair: rejected");
        assertThat(assessments).hasValue(1);
    }

    @Test
    void forkLeavesItsOriginAsItIs() {
        AgenticScope origin = suspend("origin");

        AgenticScope fork = origin.fork(suspension(origin).id(), "fork");

        assertThat(decide(fork, "fork", "rejected")).isEqualTo("200 x chair: rejected");
        assertThat(origin.pendingResponseIds()).containsExactly("decision-of-the-manager");
        assertThat(decide(origin, "origin", "approved")).isEqualTo("200 x chair: approved");
        assertThat(assessments).hasValue(1);
    }

    private AgenticScope suspend(String orderId) {
        assertThatExceptionOfType(AgenticSystemSuspendedException.class)
                .isThrownBy(() -> workflow.process(orderId, ORDER));
        return workflow.getAgenticScope(orderId);
    }

    private String decide(AgenticScope scope, String orderId, String decision) {
        assertThat(scope.completePendingResponse("decision-of-the-manager", decision)).isTrue();
        return workflow.process(orderId, ORDER);
    }

    private static AgenticScopeCheckpoint suspension(AgenticScope scope) {
        for (AgenticScopeCheckpoint checkpoint : scope.checkpoints()) {
            if (checkpoint.event() == AgenticScopeCheckpoint.Event.SUSPENDED) {
                return checkpoint;
            }
        }
        throw new AssertionError("No checkpoint of a suspension in " + scope.checkpoints());
    }
}
