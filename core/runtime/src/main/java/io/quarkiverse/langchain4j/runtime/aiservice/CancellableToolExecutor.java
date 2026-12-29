package io.quarkiverse.langchain4j.runtime.aiservice;

import java.util.concurrent.CompletableFuture;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;
import io.quarkiverse.langchain4j.runtime.tool.CancellableToolCall;

/**
 * The executor of a tool of an invocation that can be cancelled, which is the invocation of an AI service method
 * returning a {@code Multi}. Once the invocation is cancelled the tool is not executed any more, or is stopped if it is
 * running (see {@link CancellableToolCall}), and the call gets a result that says so: the tool loop of LangChain4j
 * stores a result for every tool call of a response, which keeps the chat memory consistent.
 */
final class CancellableToolExecutor implements ToolExecutor {

    static final String CANCELLED_RESULT = "Tool execution was cancelled";

    private final ToolExecutor delegate;
    private final InvocationCancellation cancellation;

    CancellableToolExecutor(ToolExecutor delegate, InvocationCancellation cancellation) {
        this.delegate = delegate;
        this.cancellation = cancellation;
    }

    @Override
    public String execute(ToolExecutionRequest request, Object memoryId) {
        return executeWithContext(request, InvocationContext.builder().chatMemoryId(memoryId).build()).resultText();
    }

    @Override
    public ToolExecutionResult executeWithContext(ToolExecutionRequest request, InvocationContext invocationContext) {
        CancellableToolCall call = cancellation.startTool();
        if (call == null) {
            return cancelledResult();
        }
        try {
            return delegate.executeWithContext(request, invocationContext);
        } catch (Exception e) {
            if (call.isStopped()) {
                return cancelledResult();
            }
            throw e;
        } finally {
            cancellation.endTool(call);
        }
    }

    @Override
    public CompletableFuture<ToolExecutionResult> executeAsync(ToolExecutionRequest request,
            InvocationContext invocationContext) {
        if (cancellation.isCancelled()) {
            return CompletableFuture.completedFuture(cancelledResult());
        }
        return delegate.executeAsync(request, invocationContext);
    }

    private static ToolExecutionResult cancelledResult() {
        return ToolExecutionResult.builder().isError(true).resultText(CANCELLED_RESULT).build();
    }
}
