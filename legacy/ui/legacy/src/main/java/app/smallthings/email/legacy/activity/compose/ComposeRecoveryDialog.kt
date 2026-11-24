package app.smallthings.email.legacy.activity.compose

import android.content.DialogInterface
import android.os.AsyncTask
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.fragment.NativeLegacyDialogSheet
import app.smallthings.email.legacy.ui.R

/** Re-entering a composer reconciles account-local attempts even without an activity state Bundle. */
class ComposeRecoveryDialog(private val activity: FragmentActivity, private val mail: MessagingController, private val acknowledged: (String) -> Unit) {
    companion object {
        // All MessageCompose instances run in the one application UI process. A cold process
        // starts with no live builders; database descriptors remain available for recovery.
        private val live = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        @JvmStatic fun claim(id: String) { check(live.add(id)) }
        @JvmStatic fun relinquish(id: String) { live.remove(id) }
    }

    private data class Query(val account: AccountId, val actionId: String?, val draftId: Long?, val session: String)
    private var clean: Query? = null
    private var sheet: NativeLegacyDialogSheet? = null
    private var generation = 0

    fun check(account: AccountId, actionId: String?, draftId: Long?, session: String,
        valid: () -> Boolean, cleared: Runnable) {
        val query = Query(account, actionId, draftId, session)
        if (clean == query && valid()) {
            cleared.run()
            return
        }
        close()
        val request = generation
        AsyncTask.execute {
            val result = runCatching { mail.composerRecovery(account, actionId, draftId, session).firstOrNull {
                it.id == actionId || it.session == session || (draftId != null && it.draftId == draftId) ||
                    (it.draftId == null && it.id !in live)
            } }
            activity.runOnUiThread {
                if (generation != request || !valid() || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    return@runOnUiThread
                }
                val action = result.getOrElse { failure(); return@runOnUiThread }
                if (action == null) {
                    clean = query
                    cleared.run()
                    return@runOnUiThread
                }
                if (action.id in live) {
                    Toast.makeText(activity, R.string.compose_recovery_busy, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val message = if (action.queued) R.string.compose_recovery_queued else R.string.compose_recovery_prepared
                val confirm = if (action.queued) R.string.compose_recovery_acknowledge else R.string.compose_recovery_retire
                sheet = NativeLegacyDialogSheet.confirmation(
                    activity.window.decorView, activity.getString(R.string.compose_recovery_title),
                    activity.getString(message), activity.getString(confirm), activity.getString(android.R.string.cancel),
                    { which ->
                        close()
                        if (which == DialogInterface.BUTTON_POSITIVE && valid() && action.id !in live) {
                            AsyncTask.execute {
                                try {
                                    if (action.queued) {
                                        if (mail.finishComposerSend(account, action.id)) {
                                            mail.releaseComposerReceipt(account, action.id)
                                            activity.runOnUiThread { if (!activity.isDestroyed) acknowledged(action.id) }
                                        } else activity.runOnUiThread {
                                            if (!activity.isFinishing && !activity.isDestroyed) {
                                                Toast.makeText(activity, R.string.compose_recovery_cleanup_pending, Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    } else mail.retireComposerSend(account, action.id, action.session)
                                } catch (_: Exception) {
                                    activity.runOnUiThread { if (!activity.isFinishing && !activity.isDestroyed) failure() }
                                }
                            }
                        }
                    }, { close() },
                ).also { it.dialog.show(); it.setOwnerResumed(true) }
            }
        }
    }

    private fun failure() {
        Toast.makeText(activity, R.string.compose_recovery_unavailable, Toast.LENGTH_LONG).show()
    }

    fun close() {
        ++generation
        clean = null
        sheet?.let { it.dialog.dismiss(); it.close() }
        sheet = null
    }
}
