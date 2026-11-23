package app.smallthings.email.compat.feature.account.server.settings.ui.common

import app.smallthings.email.feature.account.server.settings.ui.common.AuthenticationError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Ephemeral password warnings remain independent of account validation state. */
internal class PasswordAuthenticationWarning(
    private val scope: CoroutineScope,
    private val onChanged: (AuthenticationError?) -> Unit,
) {
    private var warning: AuthenticationError? = null
    private var clearJob: Job? = null
    private var generation = 0L

    fun show(error: AuthenticationError?) {
        // Repeated identical failures do not restart the original warning's lifetime.
        if (warning == error) return
        val nextGeneration = ++generation
        clearJob?.cancel()
        clearJob = null
        warning = error
        onChanged(error)
        // The rendering callback may synchronously retire the owner.
        if (error != null && generation == nextGeneration) {
            clearJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                delay(5_000)
                if (generation == nextGeneration) {
                    clearJob = null
                    show(null)
                }
            }
        }
    }

    /** Clears transient state on disposal, while allowing the same retained form to reattach. */
    fun reset() {
        generation++
        clearJob?.cancel()
        clearJob = null
        if (warning != null) {
            warning = null
            onChanged(null)
        }
    }
}
