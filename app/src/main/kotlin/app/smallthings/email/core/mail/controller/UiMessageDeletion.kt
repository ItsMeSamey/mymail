package app.smallthings.email.legacy.controller

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.android.account.Expunge
import app.smallthings.email.feature.account.AccountId
import java.util.concurrent.atomic.AtomicBoolean

internal data class UiDeleteRow(val reference: MessageReference, val databaseId: Long, val uidValidity: Long)

internal data class UiDeletePolicy(
    val trash: Long?, val spam: Long?, val delete: DeletePolicy, val expunge: Expunge, val markRead: Boolean, val immediate: Boolean,
)

internal data class UiDeleteGroup(val accountId: AccountId, val folderId: Long, val outbox: Boolean, val policy: UiDeletePolicy)

internal class UiMessageDeletion(
    val rows: Set<UiDeleteRow>,
    val holdsOutbox: Boolean,
    private val release: () -> Unit,
    private var projection: (() -> Unit)? = null,
    private val releaseDelivery: (Boolean, (Int) -> Unit) -> Unit = { _, done -> done(0) },
    private val commit: (Set<UiDeleteRow>, (Int) -> Unit) -> Unit,
) {
    private val settled = AtomicBoolean()
    private val released = AtomicBoolean()

    /** The current reader performs its configured navigation before the list can publish its own row removal. */
    fun publish() {
        val apply = projection ?: return
        projection = null
        try {
            apply()
        } catch (failure: Throwable) {
            abandon()
            throw failure
        }
    }

    private fun releaseOnce(restoreDelivery: Boolean, onReleased: (Int) -> Unit) {
        if (!released.compareAndSet(false, true)) return
        try {
            release()
        } finally {
            releaseDelivery(restoreDelivery, onReleased)
        }
    }

    /** Only the user's Undo action can restore an Outbox row's prior readiness. */
    fun undo(onFailure: (Int) -> Unit = {}) = cancel(restoreDelivery = true, onFailure)

    fun abandon() = cancel(restoreDelivery = false) {}

    private fun cancel(restoreDelivery: Boolean, onFailure: (Int) -> Unit) {
        if (!settled.compareAndSet(false, true)) return
        projection = null
        releaseOnce(restoreDelivery, onFailure)
    }

    fun submit(onComplete: (Int) -> Unit = {}) = submit(rows, onComplete)

    fun submit(selected: Set<UiDeleteRow>, onComplete: (Int) -> Unit) {
        if (!settled.compareAndSet(false, true)) return
        val finish = { failures: Int ->
            releaseOnce(restoreDelivery = false) { onComplete(failures) }
        }
        try {
            if (selected.isEmpty()) finish(0) else commit(selected, finish)
        } catch (_: Exception) {
            finish(selected.size)
        }
    }
}
