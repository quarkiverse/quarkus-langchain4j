package io.quarkiverse.langchain4j.runtime.aiservice;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.quarkiverse.langchain4j.runtime.tool.CancellableToolCall;

/**
 * The cancellation of an invocation of an AI service method returning a {@code Multi}. It is checked by the model of
 * the invocation before it passes on a response or sends a request, and by the tools before they are executed. It also
 * stops the tools that are running.
 */
final class InvocationCancellation {

    private final boolean interruptTools;
    private final Set<CancellableToolCall> runningTools = new HashSet<>();
    private volatile boolean cancelled;

    InvocationCancellation(boolean interruptTools) {
        this.interruptTools = interruptTools;
    }

    boolean isCancelled() {
        return cancelled;
    }

    void cancel() {
        List<CancellableToolCall> toolsToCancel;
        synchronized (this) {
            cancelled = true;
            toolsToCancel = new ArrayList<>(runningTools);
        }
        for (CancellableToolCall tool : toolsToCancel) {
            tool.cancel();
        }
    }

    /**
     * @return the call of the tool, or {@code null} if the invocation is cancelled and the tool must not be executed
     */
    synchronized CancellableToolCall startTool() {
        if (cancelled) {
            return null;
        }
        CancellableToolCall tool = CancellableToolCall.start(interruptTools);
        runningTools.add(tool);
        return tool;
    }

    void endTool(CancellableToolCall tool) {
        tool.end();
        synchronized (this) {
            runningTools.remove(tool);
        }
    }
}
