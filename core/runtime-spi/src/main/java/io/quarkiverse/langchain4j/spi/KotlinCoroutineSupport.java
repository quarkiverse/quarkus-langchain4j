package io.quarkiverse.langchain4j.spi;

import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.Flow;

/**
 * Bridges AI service methods whose Kotlin signature uses Kotlin coroutines (a trailing
 * {@code kotlin.coroutines.Continuation} parameter, i.e. {@code suspend} functions) or the
 * {@code kotlinx.coroutines.flow.Flow} return type to the runtime of this extension.
 * <p>
 * Implementations are registered through {@link KotlinCoroutineSupportHolder} by the companion Kotlin module so that
 * the core extension stays free of a Kotlin dependency. Applications not using Kotlin never load the implementation
 * and therefore do not need any Kotlin class on their classpath.
 */
public interface KotlinCoroutineSupport {

    /**
     * Executes the task on the given executor, and either returns its result directly (when the task completed before
     * the caller had to suspend) or arranges for the continuation to be resumed with the result and returns the Kotlin
     * {@code COROUTINE_SUSPENDED} singleton. The task is always executed on the given executor, so the calling
     * coroutine is never blocked.
     *
     * @param executor the executor on which the task runs, so the calling coroutine is never blocked
     * @param continuation the {@code kotlin.coroutines.Continuation} of the calling suspend function
     * @param task the work to run on the executor, producing the value handed back to the caller
     * @return the task result, or the Kotlin {@code COROUTINE_SUSPENDED} singleton when the continuation will be resumed
     */
    Object suspend(Executor executor, Object continuation, Callable<Object> task);

    /**
     * Converts the {@link Flow.Publisher} produced for a {@code Multi}-shaped AI service method into a
     * {@code kotlinx.coroutines.flow.Flow}. Requires {@code org.jetbrains.kotlinx:kotlinx-coroutines-jdk9} on the
     * classpath (which the deployment already validates when a {@code Flow} method is declared).
     *
     * @param publisher the {@code Multi} stream produced by the runtime, exposed as a
     *        {@code java.util.concurrent.Flow.Publisher}
     * @return the resulting {@code kotlinx.coroutines.flow.Flow}
     */
    Object toFlow(Flow.Publisher<?> publisher);
}
