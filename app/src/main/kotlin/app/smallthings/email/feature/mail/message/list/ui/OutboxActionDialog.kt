package app.smallthings.email.legacy.ui.messagelist

import android.content.DialogInterface
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.controller.MessagingControllerWrapper
import app.smallthings.email.legacy.fragment.NativeLegacyDialogSheet
import app.smallthings.email.legacy.mailstore.OutboxDeliveryStatus
import app.smallthings.email.legacy.mailstore.OutboxDraftMoveResult
import app.smallthings.email.legacy.mailstore.OutboxFilingResult
import app.smallthings.email.android.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun Fragment.showOutboxDeliveryActions(
    controller: MessagingControllerWrapper,
    messages: List<MessageReference>,
    hasDraftsFolder: Boolean,
    onMoveToDrafts: () -> Unit = {},
) {
    if (messages.isEmpty()) return
    val references = messages.toList()
    val lifecycle = viewLifecycleOwner.lifecycle
    val scope = viewLifecycleOwner.lifecycleScope
    scope.launch {
        val statuses = try {
            withContext(Dispatchers.IO) { references.map(controller::getOutboxDeliveryStatus) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Toast.makeText(requireContext(), R.string.outbox_delivery_read_error, Toast.LENGTH_SHORT).show()
            return@launch
        }
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch

        val first = references.first()
        fun retryFiling() {
            controller.retryAcceptedOutboxFiling(first) { result ->
                scope.launch outcome@{
                    if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@outcome
                    val text = when (result) {
                        OutboxFilingResult.SAVED_TO_SENT -> R.string.outbox_delivery_filed
                        OutboxFilingResult.CLEANED_UP -> R.string.outbox_delivery_cleaned
                        OutboxFilingResult.SAVE_FAILED -> R.string.outbox_delivery_accepted
                        OutboxFilingResult.CLEANUP_FAILED -> R.string.outbox_delivery_cleanup
                        OutboxFilingResult.BUSY -> R.string.outbox_delivery_busy
                        OutboxFilingResult.UNAVAILABLE -> R.string.outbox_delivery_unavailable
                    }
                    Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show()
                }
            }
        }
        fun moveToDrafts(confirmUnconfirmed: Boolean) {
            controller.moveToDraftsFolder(first.accountId, first.folderId, references, confirmUnconfirmed) { result ->
                scope.launch moveOutcome@{
                    if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@moveOutcome

                    when (result) {
                        OutboxDraftMoveResult.MOVED -> onMoveToDrafts()
                        OutboxDraftMoveResult.BUSY ->
                            Toast.makeText(requireContext(), R.string.outbox_delivery_busy, Toast.LENGTH_LONG).show()
                        OutboxDraftMoveResult.UNAVAILABLE ->
                            Toast.makeText(requireContext(), R.string.outbox_delivery_unavailable, Toast.LENGTH_LONG).show()
                        OutboxDraftMoveResult.FAILED ->
                            Toast.makeText(requireContext(), R.string.outbox_delivery_move_failed, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        val action = if (references.size != 1 && statuses.any { it != null }) {
            DeliveryAction(R.string.outbox_delivery_review_one)
        } else {
            when (statuses.first()) {
                OutboxDeliveryStatus.PAUSED_FOR_DELETE -> if (hasDraftsFolder) {
                    DeliveryAction(R.string.outbox_delivery_paused, R.string.move_to_drafts_action) { moveToDrafts(false) }
                } else {
                    DeliveryAction(R.string.outbox_delivery_paused)
                }
                OutboxDeliveryStatus.SENDING -> DeliveryAction(
                    R.string.outbox_delivery_busy, dismissLabel = R.string.outbox_delivery_close,
                )
                OutboxDeliveryStatus.UNCONFIRMED -> if (hasDraftsFolder) {
                    DeliveryAction(R.string.outbox_delivery_create_draft_warning, R.string.outbox_delivery_create_draft) {
                        moveToDrafts(true)
                    }
                } else {
                    DeliveryAction(R.string.outbox_delivery_unconfirmed)
                }
                OutboxDeliveryStatus.ACCEPTED -> DeliveryAction(
                    R.string.outbox_delivery_accepted, R.string.outbox_delivery_retry_filing,
                ) { retryFiling() }
                OutboxDeliveryStatus.ACCEPTED_DISCARD_PENDING -> DeliveryAction(
                    R.string.outbox_delivery_cleanup, R.string.outbox_delivery_retry_cleanup,
                ) { retryFiling() }
                null -> if (hasDraftsFolder) {
                    DeliveryAction(R.string.outbox_delivery_ready, R.string.move_to_drafts_action) { moveToDrafts(false) }
                } else {
                    DeliveryAction(R.string.outbox_delivery_ready)
                }
            }
        }
        presentOutboxAction(lifecycle, action)
    }
}

private data class DeliveryAction(
    val message: Int,
    val confirm: Int? = null,
    val dismissLabel: Int = android.R.string.cancel,
    val onConfirm: (() -> Unit)? = null,
)

private fun Fragment.presentOutboxAction(lifecycle: Lifecycle, action: DeliveryAction) {
    lateinit var sheet: NativeLegacyDialogSheet
    var decided = false
    sheet = NativeLegacyDialogSheet.confirmation(
        requireActivity().window.decorView,
        getString(R.string.outbox_delivery_title),
        getString(action.message),
        action.confirm?.let { getString(it) },
        getString(action.dismissLabel),
        { button ->
            if (!decided && button == DialogInterface.BUTTON_POSITIVE &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            ) {
                decided = true
                action.onConfirm?.invoke()
            }
            sheet.dialog.dismiss()
        },
        { sheet.dialog.dismiss() },
    )
    val observer = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_RESUME -> sheet.setOwnerResumed(true)
            Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_DESTROY -> {
                sheet.setOwnerResumed(false)
                sheet.dialog.dismiss()
            }
            else -> Unit
        }
    }
    sheet.dialog.setOnDismissListener {
        lifecycle.removeObserver(observer)
        sheet.close()
    }
    lifecycle.addObserver(observer)
    try {
        sheet.dialog.show()
    } catch (e: RuntimeException) {
        lifecycle.removeObserver(observer)
        sheet.close()
        throw e
    }
}

internal fun Fragment.performOutboxDeleteIfAvailable(
    controller: MessagingControllerWrapper,
    messages: List<MessageReference>,
    action: () -> Unit,
) {
    val lifecycle = viewLifecycleOwner.lifecycle
    val references = messages.toList()
    viewLifecycleOwner.lifecycleScope.launch {
        val busy = try {
            withContext(Dispatchers.IO) {
                references.any { controller.getOutboxDeliveryStatus(it) == OutboxDeliveryStatus.SENDING }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Toast.makeText(requireContext(), R.string.outbox_delivery_read_error, Toast.LENGTH_SHORT).show()
            return@launch
        }
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
        if (busy) {
            Toast.makeText(requireContext(), R.string.outbox_delivery_busy, Toast.LENGTH_LONG).show()
        } else {
            action()
        }
    }
}
