package io.quarkiverse.langchain4j.runtime.tool;

import dev.langchain4j.invocation.LangChain4jManaged;

/**
 * Bound to an invocation of an AI service, with {@link LangChain4jManaged#setCurrent}, to leave the compensating actions
 * of its tools out: LangChain4j is not given them for that invocation, so it cannot undo what these tools did.
 * <p>
 * The agentic extension binds it to the invocations of an agent for a workflow that does not compensate it, because
 * langchain4j-agentic enables the compensation on the agent itself, which the workflows using it share.
 */
public final class ToolCompensationDisabled implements LangChain4jManaged {

    public static final ToolCompensationDisabled INSTANCE = new ToolCompensationDisabled();

    private ToolCompensationDisabled() {
    }
}
