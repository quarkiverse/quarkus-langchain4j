package io.quarkiverse.langchain4j.kotlin.runtime

import io.quarkiverse.langchain4j.spi.KotlinCoroutineSupport
import org.jboss.logging.Logger
import java.util.concurrent.Callable
import java.util.concurrent.Executor
import java.util.concurrent.Flow
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.jdk9.asFlow

private const val RUNNING = 0
private const val COMPLETED = 1
private const val SUSPENDED = 2

/**
 * Kotlin implementation of [KotlinCoroutineSupport] that uses the Kotlin coroutines API directly instead of resolving
 * it reflectively. Registered at static init by the deployment processor of this module, so that the core extension
 * keeps no Kotlin dependency.
 */
class KotlinCoroutineSupportImpl : KotlinCoroutineSupport {

    private val log = Logger.getLogger(KotlinCoroutineSupportImpl::class.java)

    override fun `suspend`(executor: Executor, continuation: Any?, task: Callable<Any?>): Any? {
        val handoff = Handoff()
        executor.execute {
            var value: Any? = null
            var failure: Throwable? = null
            try {
                value = task.call()
            } catch (t: Throwable) {
                // we need to catch everything here, including Errors, to resume the coroutine
                failure = t
            }
            handoff.complete(continuation, value, failure)
        }
        return handoff.committedResult()
    }

    override fun toFlow(publisher: Flow.Publisher<*>): Any? {
        return publisher.asFlow()
    }

    private fun resume(continuation: Any?, value: Any?, failure: Throwable?) {
        try {
            @Suppress("UNCHECKED_CAST")
            val caller = continuation as Continuation<Any?>
            if (failure == null) {
                caller.resume(value)
            } else {
                caller.resumeWithException(failure)
            }
        } catch (t: Throwable) {
            // the coroutine machinery resumes on another thread, nothing else we can do
            log.error("Unable to resume the Kotlin continuation", t)
        }
    }

    /**
     * Lets the task and the calling coroutine agree on who is responsible for delivering the result: the worker
     * thread either completes the task before the caller commits to suspending (in which case the caller returns the
     * result directly) or resumes the continuation afterwards.
     */
    private inner class Handoff {

        private var state = RUNNING // guarded by this
        private var result: Any? = null
        private var failure: Throwable? = null

        fun complete(continuation: Any?, value: Any?, failure: Throwable?) {
            synchronized(this) {
                if (state == RUNNING) {
                    // the caller did not commit to suspending yet, it will return the value directly
                    this.result = value
                    this.failure = failure
                    this.state = COMPLETED
                    return
                }
            }
            resume(continuation, value, failure)
        }

        fun committedResult(): Any? {
            synchronized(this) {
                if (state == COMPLETED) {
                    return resultOrThrow()
                }
                state = SUSPENDED
                return COROUTINE_SUSPENDED
            }
        }

        private fun resultOrThrow(): Any? {
            val f = failure
            if (f != null) {
                throw if (f is RuntimeException) f else RuntimeException(f)
            }
            return result
        }
    }
}
