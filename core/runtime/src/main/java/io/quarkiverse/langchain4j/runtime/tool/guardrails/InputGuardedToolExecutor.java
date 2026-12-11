package io.quarkiverse.langchain4j.runtime.tool.guardrails;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;
import io.quarkiverse.langchain4j.runtime.tool.QuarkusToolExecutor;

/**
 * The executor of a tool whose input guardrails ran before the tool call was decided, see
 * {@link ToolInputGuardrailBridge}: it runs the tool without them. The output guardrails of the tool still run.
 * <p>
 * Temporary, like the bridge: it goes away when the tool guardrails of LangChain4j replace the ones of the extension.
 */
public final class InputGuardedToolExecutor implements ToolExecutor {

    /**
     * Set while this executor calls its tool, on the thread that calls it: {@link ToolGuardrailsWrapper} is called on
     * that thread, before the tool moves to another one.
     */
    private static final ThreadLocal<Boolean> INPUT_GUARDED = new ThreadLocal<>();

    private final QuarkusToolExecutor delegate;

    public InputGuardedToolExecutor(QuarkusToolExecutor delegate) {
        this.delegate = delegate;
    }

    public QuarkusToolExecutor delegate() {
        return delegate;
    }

    @Override
    public String execute(ToolExecutionRequest request, Object memoryId) {
        return executeWithContext(request, InvocationContext.builder().chatMemoryId(memoryId).build()).resultText();
    }

    @Override
    public ToolExecutionResult executeWithContext(ToolExecutionRequest request, InvocationContext invocationContext) {
        INPUT_GUARDED.set(Boolean.TRUE);
        try {
            return delegate.executeWithContext(request, invocationContext);
        } finally {
            INPUT_GUARDED.remove();
        }
    }

    /**
     * Whether the input guardrails of the tool call that starts on this thread already ran. The answer is given once:
     * a tool that calls another tool on the same thread does not pass it on.
     */
    static boolean takeInputGuarded() {
        boolean inputGuarded = INPUT_GUARDED.get() != null;
        INPUT_GUARDED.remove();
        return inputGuarded;
    }
}
