package app.smallthings.email.core.android.common.view

import java.lang.ref.WeakReference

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
