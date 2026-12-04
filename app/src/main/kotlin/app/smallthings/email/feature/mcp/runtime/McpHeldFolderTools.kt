package app.smallthings.email.feature.mcp.runtime

import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mcp.backend.MailBackendException
import app.smallthings.email.feature.mcp.tools.MailCommand.AppAction.Held
import app.smallthings.email.legacy.controller.HeldMailAction
import app.smallthings.email.legacy.controller.HeldMailActions
import app.smallthings.email.legacy.controller.MessagingController
import java.util.Locale

internal class McpHeldFolderTools(
    private val controller: MessagingController,
    private val accounts: LegacyAccountManager,
) {
    // APPLICATION operation results use the existing 2 KiB durable receipt limit.
    private val budget = MailResultBudget(2_048)

    fun execute(
        account: String, action: Held, reviewer: String, commit: (() -> Map<String, Any?>) -> Map<String, Any?>,
    ): Map<String, Any?> {
        val id = AccountIdFactory.of(account)
        if (accounts.findById(id)?.isFinishedSetup != true) throw MailBackendException("account_unavailable")
        return controller.runLocalMessageTransaction(id) {
            commit {
                when (action) {
                    is Held.ListPage -> controller.heldMailActionPage(id, action.folderId, action.afterId, action.limit, reviewer)?.let { page ->
                        pageResult(account, action.folderId, page)
                    } ?: mapOf("status" to "folder_unavailable")
                    is Held.Discard -> {
                        val key = HeldMailAction.Key(account, action.folderId, action.id, action.revision)
                        mapOf("status" to controller.discardHeldMailAction(id, action.folderId, key, reviewer).name.lowercase(Locale.ROOT))
                    }
                }
            }
        }
    }

    private fun pageResult(account: String, folder: Long, page: HeldMailActions.Page): Map<String, Any?> {
        val rows = mutableListOf<Map<String, Any?>>()
        fun payload(next: Long?) = mapOf(
            "account_id" to account, "folder_id" to folder.toString(),
            "actions" to rows.toList(), "next_after_id" to next?.toString(),
        )
        for ((index, action) in page.actions.withIndex()) {
            rows += row(action)
            val continuation = if (index < page.actions.lastIndex) action.key.id else page.nextAfterId
            if (!budget.fits(payload(continuation))) {
                rows.removeAt(rows.lastIndex)
                if (index == 0) throw MailBackendException("result_too_large")
                return budget.requireFits(payload(page.actions[index - 1].key.id))
            }
        }
        return budget.requireFits(payload(page.nextAfterId))
    }

    private fun row(action: HeldMailAction): Map<String, Any?> = buildMap {
        put("held_id", action.key.id.toString())
        put("expected_revision", action.key.revision)
        put("operation", action.operation.name.lowercase(Locale.ROOT))
        put("disposition", action.disposition.name.lowercase(Locale.ROOT))
        val wholeFolder = action.operation == HeldMailAction.Operation.EMPTY_SPAM || action.operation == HeldMailAction.Operation.EMPTY_TRASH
        put("message_count", if (wholeFolder) null else action.count)
        val truncated = mutableListOf<String>()
        fun label(name: String, text: String?) {
            if (text == null || text.length <= 48 || text.codePointCount(0, text.length) <= 48) put(name, text)
            else {
                put(name, text.substring(0, text.offsetByCodePoints(0, 48)))
                truncated += name
            }
        }
        label("source", action.source)
        label("destination", action.destination)
        label("first_uid", action.firstUid)
        if (truncated.isNotEmpty()) put("truncated_fields", truncated)
    }
}
