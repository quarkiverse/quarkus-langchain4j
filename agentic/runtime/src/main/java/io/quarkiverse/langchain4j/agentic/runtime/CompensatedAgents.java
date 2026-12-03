package io.quarkiverse.langchain4j.agentic.runtime;

import java.util.HashSet;
import java.util.Set;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.internal.AgentExecutor;
import dev.langchain4j.agentic.internal.InternalAgent;
import dev.langchain4j.agentic.observability.AgentListener;
import dev.langchain4j.agentic.observability.AgentRequest;
import dev.langchain4j.agentic.planner.AgentInstance;
import dev.langchain4j.agentic.scope.AgenticScope;
import io.quarkiverse.langchain4j.runtime.tool.ToolCompensationDisabled;

/**
 * Keeps the cross-agent compensation of a workflow to that workflow.
 * <p>
 * langchain4j-agentic enables the compensation on an agent, for good, as soon as a workflow declaring
 * {@code compensateOnError} gets it as a sub-agent. A leaf agent is a bean here, shared by the workflows using it, so the
 * tools it executes for any of them would be compensated. To avoid it, this listener of the agents orchestrating
 * sub-agents records in the agentic scope, when a root agent is called, the leaf agents that the call compensates, and
 * the other leaf agents are then invoked with {@link ToolCompensationDisabled}.
 * <p>
 * One case is not told apart: a leaf agent that a root agent has both under a workflow that compensates and under one
 * that does not is compensated for both.
 */
final class CompensatedAgents implements AgentListener {

    static final CompensatedAgents LISTENER = new CompensatedAgents();

    private static final String KEY = CompensatedAgents.class.getName();

    private CompensatedAgents() {
    }

    @Override
    public void beforeAgentInvocation(AgentRequest request) {
        AgentInstance agent = request.agent();
        if (agent.parent() == null && !agent.leaf() && agent instanceof InternalAgent rootAgent) {
            Set<Class<?>> compensated = new HashSet<>();
            collect(rootAgent, compensated);
            request.agenticScope().writeExecutionContext(KEY, compensated);
        }
    }

    private static void collect(InternalAgent orchestrator, Set<Class<?>> compensated) {
        for (AgentInstance subagent : orchestrator.subagents()) {
            if (!subagent.leaf()) {
                if (subagent instanceof InternalAgent nestedOrchestrator) {
                    collect(nestedOrchestrator, compensated);
                }
            } else if (orchestrator.compensateOnError() || declaresCompensation(subagent)) {
                compensated.add(subagent.type());
            }
        }
    }

    /**
     * Not {@code compensateOnError()} of the agent: a shared one also answers for the last workflow that got it.
     */
    private static boolean declaresCompensation(AgentInstance leafAgent) {
        if (leafAgent instanceof AgentExecutor executor) {
            Agent agent = executor.agentInvoker().method().getAnnotation(Agent.class);
            return agent != null && agent.compensateOnError();
        }
        return false;
    }

    /**
     * @return whether the agent of the given type is invoked for a call of a root agent that does not compensate it
     */
    static boolean leavesOut(AgenticScope agenticScope, Class<?> agentType) {
        return agenticScope != null && agenticScope.executionContext(KEY) instanceof Set<?> compensated
                && !compensated.contains(agentType);
    }
}
