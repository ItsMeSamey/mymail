package app.smallthings.email.feature.mcp.ui

import android.text.BidiFormatter
import android.text.format.DateFormat
import android.view.View
import app.smallthings.email.android.R
import java.util.Date
import app.smallthings.email.core.ui.nativeui.MailParagraphRole

/** Acknowledges one uncertain result. This sheet never prepares, replays or executes mail work. */
internal class McpRecoverySheet(
    anchor: View,
    initial: McpUiRecoveryRequest,
    private val vm: McpUiViewModel,
) : AutoCloseable {
    private val owned = initial
    private var closed = false
    private val sheet = McpNativeSheet(anchor, anchor.context.getString(R.string.mcp_uncertain_result)) { dismissOwned() }
    private val context = sheet.context
    private val warning = sheet.paragraph(sheet.body)
    private val connection = sheet.paragraph(sheet.body, MailParagraphRole.LABEL_LARGE)
    private val action = sheet.paragraph(sheet.body)
    private val created = sheet.paragraph(sheet.body)
    private val operation = sheet.paragraph(sheet.body)
    private val status = sheet.paragraph(sheet.body)
    private val cancel = sheet.button(sheet.actions, context.getString(R.string.mcp_cancel)) { dismissOwned() }
    private val allow = sheet.button(sheet.actions, context.getString(R.string.mcp_allow_new_attempt), filled = true) {
        if (canAcknowledge(vm.snapshots.value, vm.state.value)) {
            vm.allowNewAttempt(owned.id, owned.revision, owned.fingerprint)
        } else bind(vm.snapshots.value, vm.state.value)
    }

    init {
        sheet.setDismissalAdmission { owned.id !in vm.state.value.busy }
        bind(vm.snapshots.value, vm.state.value)
        sheet.show()
    }

    fun bind(snapshot: McpUiSnapshot, state: McpUiViewState) {
        if (closed) return
        sheet.rebindAppearance()
        connection.setPlainText(context.getString(R.string.mcp_recovery_connection, isolate(owned.connectionName)))
        action.setPlainText(context.getString(R.string.mcp_recovery_action, context.getString(owned.capability.labelResource())))
        val date = Date(owned.createdAtMillis)
        val time = context.getString(R.string.mcp_recovery_datetime,
            DateFormat.getDateFormat(context).format(date), DateFormat.getTimeFormat(context).format(date))
        created.setPlainText(context.getString(R.string.mcp_recovery_created, time))
        operation.setPlainText(context.getString(R.string.mcp_recovery_operation, isolate(owned.clientOperationId)))
        warning.setPlainText(context.getString(R.string.mcp_recovery_warning))
        val busy = owned.id in state.busy
        val available = canAcknowledge(snapshot, state)
        cancel.bind(enabled = !busy && owns(state.recovery))
        allow.bind(enabled = available)
        status.visibility = if (available) View.GONE else View.VISIBLE
        status.setPlainText(context.getString(when {
            busy -> R.string.mcp_loading
            !snapshot.available -> R.string.mcp_unavailable
            else -> R.string.mcp_stale
        }))
        sheet.refreshDismissalAdmission()
    }

    private fun owns(value: McpUiRecoveryRequest?): Boolean = value == owned

    // Global disable and connection revocation do not hide an unresolved result.
    // The coordinator revalidates this exact record and only records acknowledgement.
    private fun canAcknowledge(snapshot: McpUiSnapshot, state: McpUiViewState): Boolean =
        !closed && snapshot.available && owns(state.recovery) && owned.id !in state.busy &&
            snapshot.recoveryRequests.any { it == owned }

    private fun dismissOwned() {
        if (!closed && owns(vm.state.value.recovery) && owned.id !in vm.state.value.busy) vm.closeRecovery()
    }

    override fun close() {
        if (closed) return
        closed = true
        // Configuration/route retirement must not clear a newer or retained ViewModel selection.
        sheet.close()
    }

    private fun isolate(value: String): String = BidiFormatter.getInstance().unicodeWrap(value)
}
