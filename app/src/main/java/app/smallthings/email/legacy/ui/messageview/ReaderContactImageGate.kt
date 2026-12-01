package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.ShowPictures
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owns the delayed contact check for one reader document. The caller starts and releases it on the UI thread. */
internal class ReaderContactImageGate(
    private val lookupDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private var pending: Request? = null
    private var job: Job? = null

    fun defer(
        lookup: suspend () -> Boolean,
        isCurrent: () -> Boolean,
        canAllow: () -> Boolean = { true },
        allow: () -> Unit,
    ) {
        clear()
        pending = Request(lookup, isCurrent, canAllow, allow)
    }

    fun resolve(scope: CoroutineScope) {
        val request = pending ?: return
        if (job?.isActive == true || !request.isCurrent()) return

        job = scope.launch {
            val trusted = withContext(lookupDispatcher) {
                try {
                    request.lookup()
                } catch (exception: CancellationException) {
                    throw exception
                } catch (_: RuntimeException) {
                    false
                }
            }

            if (pending !== request || !request.isCurrent()) return@launch
            pending = null
            if (trusted && request.canAllow()) request.allow()
        }
    }

    fun pause() {
        job?.cancel()
        job = null
    }

    fun clear() {
        pause()
        pending = null
    }

    private class Request(
        val lookup: suspend () -> Boolean,
        val isCurrent: () -> Boolean,
        val canAllow: () -> Boolean,
        val allow: () -> Unit,
    )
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
