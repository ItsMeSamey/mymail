package app.smallthings.email.core.android.common.view

import java.lang.ref.WeakReference
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicReference

internal fun <T : Any> weakProviderListener(owner: WeakReference<T>, notify: (T, Boolean) -> Unit): (Boolean) -> Unit =
    { success -> owner.get()?.let { notify(it, success) } }

/** All calls, including provider completions and cancellation, run on the main thread. */
internal class ReaderProviderStartup {
    private class Listener(var callback: ((Boolean) -> Unit)?)
    private val listeners = mutableSetOf<Listener>()
    private var backgroundTasksRequested = false
    private var attempt: Any? = null
    var ready = false
        private set

    /** This optional head start never publishes full readiness or retains an activity callback. */
    fun requestBackgroundTasks(start: () -> Unit) {
        if (backgroundTasksRequested || attempt != null || ready) return
        backgroundTasksRequested = true
        start()
    }

    fun request(callback: ((Boolean) -> Unit)?, start: ((Boolean) -> Unit) -> Unit): () -> Unit {
        if (ready) {
            callback?.invoke(true)
            return {}
        }
        val listener = callback?.let { Listener(it).also(listeners::add) }
        if (attempt == null) {
            val ticket = Any()
            attempt = ticket
            start { success ->
                if (attempt === ticket) {
                    attempt = null
                    ready = success
                    val completed = listeners.toList()
                    listeners.clear()
                    for (item in completed) {
                        val notify = item.callback
                        item.callback = null
                        notify?.invoke(success)
                    }
                }
            }
        }
        return {
            if (listener != null) {
                listener.callback = null
                listeners.remove(listener)
            }
        }
    }
}

/** AndroidX 1.18 submits its provider bootstrap before installing the outcome receiver. */
internal class ReaderProviderBootstrapExecutor(
    private val delegate: Executor,
    onBootstrapFailure: () -> Unit,
) : Executor {
    private val initialFailure = AtomicReference<(() -> Unit)?>(onBootstrapFailure)

    override fun execute(command: Runnable) {
        val reportFailure = initialFailure.getAndSet(null)
        if (reportFailure == null) {
            delegate.execute(command)
            return
        }
        try {
            delegate.execute {
                try {
                    command.run()
                } catch (_: RuntimeException) {
                    reportFailure()
                }
            }
        } catch (_: RejectedExecutionException) {
            reportFailure()
        }
    }
}

/** Dispatch first, preserving the entry timestamp even if the QA sink blocks. */
internal inline fun ReaderOpenQaTrace.Trace?.observeProviderDispatch(phase: String, dispatch: () -> Unit) {
    if (this == null) {
        dispatch()
        return
    }
    val observedAt = System.nanoTime()
    dispatch()
    try {
        markAt(phase, observedAt)
    } catch (_: RuntimeException) {
        // An instrumentation sink failure must not become a bootstrap failure.
    }
}

/** The dispatcher queues work on main. Only the first delivered outcome finishes this request. */
internal fun postFirstProviderOutcome(
    post: (() -> Unit) -> Unit,
    finish: (Boolean) -> Unit,
): (Boolean) -> Unit {
    var delivered = false
    return { success ->
        post {
            if (!delivered) {
                delivered = true
                finish(success)
            }
        }
    }
}
