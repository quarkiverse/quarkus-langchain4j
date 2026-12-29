package io.quarkiverse.langchain4j.runtime.tool;

import java.util.concurrent.CompletableFuture;

/**
 * A running tool call that is stopped when its AI service invocation is cancelled: the {@code Uni} it waits for is
 * cancelled, and its thread is interrupted if that is enabled.
 */
public final class CancellableToolCall {

    /**
     * Set by the thread that calls the tool, until {@link QuarkusToolExecutor} takes it.
     */
    private static final ThreadLocal<CancellableToolCall> CURRENT = new ThreadLocal<>();

    private final Thread thread;
    private final boolean interruptible;
    private CompletableFuture<?> pendingResult;
    private boolean cancelled;
    private boolean stopped;
    private boolean ended;

    private CancellableToolCall(Thread thread, boolean interruptible) {
        this.thread = thread;
        this.interruptible = interruptible;
    }

    /**
     * Starts a tool call on the current thread, which has to {@link #end()} it.
     */
    public static CancellableToolCall start(boolean interruptible) {
        CancellableToolCall call = new CancellableToolCall(Thread.currentThread(), interruptible);
        CURRENT.set(call);
        return call;
    }

    /**
     * The tool call that starts on this thread, or {@code null}. It is given once, so that a tool that calls another
     * tool does not pass it on.
     */
    static CancellableToolCall takeCurrent() {
        CancellableToolCall call = CURRENT.get();
        CURRENT.remove();
        return call;
    }

    /**
     * Cancels the given result with this call.
     */
    void waitFor(CompletableFuture<?> result) {
        synchronized (this) {
            if (!cancelled) {
                pendingResult = result;
                return;
            }
            stopped = true;
        }
        result.cancel(true);
    }

    public void cancel() {
        CompletableFuture<?> result;
        synchronized (this) {
            if (ended) {
                return;
            }
            cancelled = true;
            result = pendingResult;
            // a tool can cancel its own invocation, and then goes on
            boolean interrupt = interruptible && thread != Thread.currentThread();
            stopped = result != null || interrupt;
            if (interrupt) {
                thread.interrupt();
            }
        }
        if (result != null) {
            result.cancel(true);
        }
    }

    /**
     * Whether the cancellation interrupted this call, or cancelled the result it waited for.
     */
    public synchronized boolean isStopped() {
        return stopped;
    }

    /**
     * Ends this call. The thread is not interrupted any more, and does not take the interruption to its next task.
     */
    public synchronized void end() {
        CURRENT.remove();
        ended = true;
        if (stopped && interruptible) {
            Thread.interrupted();
        }
    }
}
