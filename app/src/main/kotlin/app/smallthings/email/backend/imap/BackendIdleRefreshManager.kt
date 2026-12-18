package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.backend.MailBackend
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshManager
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshTimer

/** The monitor protects alarm ownership. Callbacks always run outside it. */
class BackendIdleRefreshManager(private val alarmManager: SystemAlarmManager) : IdleRefreshManager {
    private class Alarm(val time: Long)
    private val timers = ArrayList<Timer>()
    // The first two cells are Rust cadence state, followed by one deadline per callback.
    private var queue = LongArray(10)
    private var alarm: Alarm? = null

    @Synchronized
    override fun startTimer(timeout: Long, callback: () -> Unit): IdleRefreshTimer {
        require(timeout > 0)
        if (timers.size == queue.size - 2) queue = queue.copyOf(queue.size * 2)
        val minimum = queue[0]
        val sampledAt = queue[1]
        val next = plan(timeout)
        require(next > 0) { "Timeout must exceed one minute and fit elapsed time" }
        try {
            arm(next)
        } catch (failure: RuntimeException) {
            // The staged deadline is outside timers.size until Android accepts.
            queue[0] = minimum
            queue[1] = sampledAt
            throw failure
        }
        return Timer(callback).also { timers.add(it) }
    }

    private fun plan(op: Long) = MailBackend.idle(
        queue, timers.size, alarm?.time ?: 0L, if (op < 0) 0L else alarmManager.now(), op,
    )

    private fun arm(next: Long) {
        if ((alarm?.time ?: 0L) == next) return
        if (next == 0L) {
            alarm = null
            alarmManager.cancelAlarm()
        } else {
            val ticket = Alarm(next)
            alarmManager.setAlarm(next) { deliver(ticket) }
            alarm = ticket
        }
    }

    private fun rearm(next: Long) {
        try {
            arm(next)
        } catch (_: RuntimeException) {
            // Exact alarm access may change while pushing. Keep the old alarm, if
            // any, and outstanding timers for reset/next start. Never poll or fire
            // reconnects prematurely; already due callbacks must still run.
            Log.w("IdleRefresh", "Unable to rearm IMAP refresh")
        }
    }

    override fun resetTimers() = deliver(null)

    private fun deliver(ticket: Alarm?) {
        val batch = synchronized(this) {
            if (ticket != null && alarm !== ticket) return
            if (ticket == null) arm(0L) else alarm = null
            if (timers.isEmpty()) return
            val next = plan(0L)
            check(next >= 0)
            val due = ArrayList<Timer>()
            var read = 2
            var write = 2
            // Compact in registration order so an earlier callback can still
            // revoke a later one. Zero is the Rust dispatch marker.
            timers.removeAll { timer ->
                val deadline = queue[read++]
                if (deadline == 0L) due.add(timer) else {
                    queue[write++] = deadline
                    false
                }
            }
            rearm(next)
            due
        }
        // Earlier callbacks may cancel a later member of this same batch.
        for (timer in batch) timer.take()?.invoke()
    }

    private inner class Timer(action: () -> Unit) : IdleRefreshTimer {
        @Volatile private var callback: (() -> Unit)? = action
        override val isWaiting: Boolean get() = callback != null

        fun take() = synchronized(this@BackendIdleRefreshManager) {
            callback.also { callback = null }
        }

        override fun cancel() {
            synchronized(this@BackendIdleRefreshManager) {
                if (callback == null) return
                val index = timers.indexOf(this)
                if (index < 0) { callback = null; return } // Already in the dispatch batch.
                val next = plan(index.toLong().inv())
                check(next >= 0)
                callback = null
                timers.removeAt(index)
                rearm(next)
            }
        }
    }
}
