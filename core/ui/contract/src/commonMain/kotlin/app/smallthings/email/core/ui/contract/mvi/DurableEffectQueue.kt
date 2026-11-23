package app.smallthings.email.core.ui.contract.mvi

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A ViewModel-owned, single-consumer queue for foreground UI effects.
 *
 * Unlike receiving from a Channel, waiting for a pending entry does not remove it. Cancellation
 * before the handler starts therefore leaves the effect available to the next screen instance.
 * A synchronous handler and acknowledgement share one non-suspending section, including when
 * navigation inside the handler cancels the collecting coroutine. A throwing handler leaves
 * the effect pending. Clearing the owning ViewModel discards its queue and obsolete effects.
 */
public class DurableEffectQueue<EFFECT> {
    private data class Entry<T>(val id: Long, val effect: T)
    private data class QueueState<T>(
        val nextId: Long = 0,
        val closed: Boolean = false,
        val entries: List<Entry<T>> = emptyList(),
    )

    private val pending = MutableStateFlow(QueueState<EFFECT>())
    private val delivery = Mutex()

    public fun enqueue(effect: EFFECT): Unit {
        pending.update { state ->
            if (state.closed) return@update state
            state.copy(
                nextId = state.nextId + 1,
                entries = state.entries + Entry(state.nextId, effect),
            )
        }
    }

    public fun close(): Unit {
        pending.update { it.copy(closed = true, entries = emptyList()) }
    }

    public suspend fun collect(onEffect: (EFFECT) -> Unit): Unit {
        while (true) {
            pending.first { it.closed || it.entries.isNotEmpty() }
            delivery.withLock {
                if (pending.value.closed) return
                val entry = pending.value.entries.firstOrNull() ?: return@withLock
                currentCoroutineContext().ensureActive()
                onEffect(entry.effect)
                // Do not suspend here: navigation can synchronously cancel this coroutine.
                pending.update { state ->
                    state.copy(entries = state.entries.filterNot { it.id == entry.id })
                }
            }
        }
    }
}
