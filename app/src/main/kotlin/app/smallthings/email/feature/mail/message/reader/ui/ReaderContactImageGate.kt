package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.ShowPictures
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** UI thread only. Never identify a delivery by account or address: the
 * same sender can appear again on a newly bound page or after a pause. */
internal class ReaderContactGate<T : Any>(private val dispatcher: CoroutineDispatcher = Dispatchers.IO) {
    private class Request<T>(
        val lookup: suspend () -> T?,
        val current: () -> Boolean,
        val authorize: () -> Boolean,
        val deliver: (T) -> Unit,
    )

    private enum class Event { Bind, Clear, Pause, Start, Loaded, Checked }
    private var pending: Request<T>? = null
    private var job: Job? = null
    private var phase = 0

    private fun step(event: Event, current: Boolean = true, value: Boolean = false): Int {
        val plan = ReaderPresentation.contact(phase, event.ordinal, current, value)
        phase = plan and 3
        if (phase == 0) pending = null
        return plan
    }

    fun bind(lookup: suspend () -> T?, current: () -> Boolean, authorize: () -> Boolean, deliver: (T) -> Unit) {
        pending = Request(lookup, current, authorize, deliver)
        retire(Event.Bind)
    }

    fun clear() = retire(Event.Clear)
    fun pause() = retire(Event.Pause)

    private fun retire(event: Event) {
        if (pending == null && job == null) return
        step(event)
        val previous = job
        job = null
        previous?.cancel()
    }

    fun resolve(scope: () -> CoroutineScope?, enabled: () -> Boolean = { true }) {
        val request = pending ?: return
        if (job?.isActive == true || !request.current() || !enabled()) return
        val owner = scope() ?: return
        if (pending !== request || job?.isActive == true || step(Event.Start) != 2) return
        // Publish before Main.immediate can execute and synchronously re-enter.
        val task = owner.launch(start = CoroutineStart.LAZY) {
            val mine = coroutineContext[Job]
            fun owns() = pending === request && job === mine && mine?.isActive == true
            try {
                if (!owns() || !request.current() || !owns()) return@launch
                val result = withContext(dispatcher) {
                    try { request.lookup() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: RuntimeException) { null }
                }
                if (!owns()) return@launch
                val current = request.current()
                if (!owns() || step(Event.Loaded, current, result != null) != 3 || result == null) return@launch
                val allowed = request.authorize() && owns() && request.current()
                if (owns() && step(Event.Checked, true, allowed) == 4) request.deliver(result)
            } finally {
                if (job === mine) {
                    if (phase == 3) step(Event.Clear)
                    job = null
                }
            }
        }
        job = task
        task.start()
    }
}

internal class ReaderContactImageGate(lookupDispatcher: CoroutineDispatcher = Dispatchers.IO) {
    private val gate = ReaderContactGate<Unit>(lookupDispatcher)
    fun defer(lookup: suspend () -> Boolean, isCurrent: () -> Boolean,
              canAllow: () -> Boolean = { true }, allow: () -> Unit) =
        gate.bind({ if (lookup()) Unit else null }, isCurrent, canAllow) { allow() }
    fun resolve(scope: CoroutineScope) = gate.resolve({ scope })
    fun pause() = gate.pause()
    fun clear() = gate.clear()
}

internal fun allowsAutomaticContactImages(bound: LegacyAccount, current: LegacyAccount?): Boolean =
    current?.showPictures == ShowPictures.ONLY_FROM_CONTACTS && hasSameReaderAccount(bound, current)

internal fun allowsReaderContactNames(
    bound: LegacyAccount,
    current: LegacyAccount?,
    isSelectedReader: Boolean,
    contactNamesEnabled: Boolean,
): Boolean = isSelectedReader && contactNamesEnabled && hasSameReaderAccount(bound, current)

internal fun hasSameReaderAccount(bound: LegacyAccount, current: LegacyAccount?): Boolean {
    if (current == null || current.id != bound.id || current.email != bound.email) return false
    // A reimport can reuse the account ID. A credential update can keep the same reader account.
    return current.incomingServerSettings.copy(password = null) ==
        bound.incomingServerSettings.copy(password = null)
}
