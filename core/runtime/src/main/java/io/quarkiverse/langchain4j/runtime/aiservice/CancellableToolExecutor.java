package io.quarkiverse.langchain4j.runtime.aiservice;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;

/**
 * The executor of a tool of an invocation that can be cancelled, which is the invocation of an AI service method
 * returning a {@code Multi}. Once the invocation is cancelled the tool is not executed any more, and the call gets a
 * result that says so: the tool loop of LangChain4j stores a result for every tool call of a response, which keeps the
 * chat memory consistent.
 */
final class CancellableToolExecutor implements ToolExecutor {

    static final String CANCELLED_RESULT = "Tool execution was cancelled";

    private final ToolExecutor delegate;
    private final AtomicBoolean cancelled;

    CancellableToolExecutor(ToolExecutor delegate, AtomicBoolean cancelled) {
        this.delegate = delegate;
        this.cancelled = cancelled;
    }

    @Override
    public String execute(ToolExecutionRequest request, Object memoryId) {
        if (cancelled.get()) {
            return CANCELLED_RESULT;
        }
        return delegate.execute(request, memoryId);
    }

    @Override
    public ToolExecutionResult executeWithContext(ToolExecutionRequest request, InvocationContext invocationContext) {
        if (cancelled.get()) {
            return cancelledResult();
        }
        return delegate.executeWithContext(request, invocationContext);
    }

    @Override
    public CompletableFuture<ToolExecutionResult> executeAsync(ToolExecutionRequest request,
            InvocationContext invocationContext) {
        if (cancelled.get()) {
            return CompletableFuture.completedFuture(cancelledResult());
        }
        return delegate.executeAsync(request, invocationContext);
    }

    private static ToolExecutionResult cancelledResult() {
        return ToolExecutionResult.builder().isError(true).resultText(CANCELLED_RESULT).build();
    }
}
