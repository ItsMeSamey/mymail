package app.smallthings.email.feature.mcp.runtime

import app.smallthings.email.feature.mcp.backend.MailAccess
import app.smallthings.email.feature.mcp.backend.MailAttachmentLimits
import app.smallthings.email.feature.mcp.backend.MailBackend
import app.smallthings.email.feature.mcp.backend.MailBackendException
import app.smallthings.email.feature.mcp.backend.MailContent
import app.smallthings.email.feature.mcp.backend.MailDraftContent
import app.smallthings.email.feature.mcp.backend.MailMutationReceipt
import app.smallthings.email.feature.mcp.backend.PreparedMailOperation
import app.smallthings.email.feature.mcp.policy.Capability
import app.smallthings.email.feature.mcp.policy.ConnectionPolicy
import app.smallthings.email.feature.mcp.policy.PermissionMode
import app.smallthings.email.feature.mcp.tools.MailCommand
import app.smallthings.email.feature.mcp.ui.McpLocalPreview
import app.smallthings.email.legacy.ui.settings.general.StorageUsageReader
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Base64
import java.util.Locale

internal fun ConnectionPolicy.mailAccess(includeSharedCache: Boolean = false) = MailAccess(
    accountIds, includeSharedCache = includeSharedCache,
    mayMoveToTrash = mode(Capability.TRASH) == PermissionMode.ALLOW,
    mayTransferDrafts = mode(Capability.DRAFT_WRITE) == PermissionMode.ALLOW,
)

/**
 * Maps already-authorized backend work into bounded data. This adapter grants no permission,
 * approves nothing, and never dispatches mutations. The coordinator rechecks before disclosure.
 */
internal class MailToolExecutor(
    private val backend: MailBackend,
    private val budget: MailResultBudget = MailResultBudget(),
    private val storage: StorageUsageReader? = null,
) {
    private val pager = MailReadPager(budget)

    suspend fun read(command: MailCommand, access: MailAccess): Map<String, Any?> =
        read(command, access) {}

    /** Fingerprint the returned snapshot; a later backend lookup could bless different content. */
    suspend fun readForDisclosure(command: MailCommand, access: MailAccess): Pair<Map<String, Any?>, String> {
        var targetReadRevision: String? = null
        val result = read(command, MailAccess(access.accountIds, bindReadSnapshot = true)) { targetReadRevision = it }
        return result to MailLocalPreview.readFingerprint(
            command, access.accountIds, targetReadRevision, result.takeIf { command.isTargetedRead() },
        )
    }

    private suspend fun read(
        command: MailCommand,
        access: MailAccess,
        snapshot: (String?) -> Unit,
    ): Map<String, Any?> {
        requireScope(command, access)
        return when (command) {
            is MailCommand.StorageUsage -> {
                val reader = storage ?: throw MailBackendException("feature_unavailable")
                val usage = withTimeoutOrNull(3_000L) { reader.readForConnection(access.accountIds, access.includeSharedCache) }
                    ?: throw MailBackendException("storage_timeout")
                mapOf("mail_database_bytes" to usage.mailDatabases, "attachment_bytes" to usage.attachments,
                    "remote_image_cache_bytes" to usage.remoteImages)
            }
            is MailCommand.ListAccounts -> {
                val accounts = backend.listAccounts(access).sortedBy { it.id }
                if (accounts.any { it.id !in access.accountIds } || accounts.map { it.id }.distinct().size != accounts.size) {
                    invalidBackend()
                }
                pager.indexed(accounts, command.offset, command.limit, MailResultJson::account) { records, next ->
                    mapOf("accounts" to records, "offset" to command.offset, "next_offset" to next)
                }
            }
            is MailCommand.FolderSettings -> {
                val row = backend.folderSettings(access, command.accountId, command.folderId)
                snapshot(row.revision)
                mapOf("account_id" to command.accountId, "folder_id" to command.folderId.toString(),
                    "version" to row.revision, "settings" to row.values.mapKeys { it.key.key })
            }
            is MailCommand.ListFolders -> {
                val folders = backend.listFolders(access, command.accountId).sortedBy { it.id }
                if (folders.any { it.id <= 0 } || folders.map { it.id }.distinct().size != folders.size) invalidBackend()
                pager.indexed(folders, command.offset, command.limit, MailResultJson::folder) { records, next ->
                    mapOf("account_id" to command.accountId, "folders" to records,
                        "offset" to command.offset, "next_offset" to next)
                }
            }
            is MailCommand.Search -> {
                val page = backend.search(access, command.accountId, command.query)
                if (page.messages.size > command.query.limit || page.messages.any {
                        it.key.accountId != command.accountId || it.databaseId != it.key.messageId || it.databaseId <= 0 ||
                            (command.query.folderId != null && it.key.folderId != command.query.folderId) ||
                            (command.query.beforeId != null && it.databaseId >= command.query.beforeId)
                    } || page.messages.zipWithNext().any { (first, second) -> first.databaseId <= second.databaseId } ||
                    (page.nextBeforeId != null && page.nextBeforeId != page.messages.lastOrNull()?.databaseId)
                ) invalidBackend()
                pager.indexed(page.messages, 0, command.query.limit, MailResultJson::summary) { records, nextIndex ->
                    val next = if (nextIndex != null) records.lastOrNull()?.get("message_id") else page.nextBeforeId?.toString()
                    mapOf("account_id" to command.accountId, "messages" to records, "next_before_id" to next)
                }
            }
            is MailCommand.Read -> {
                if (command.draft) {
                    val content = backend.readDraft(access, command.key, command.offset, command.limit)
                    if (content.key != command.key) invalidBackend()
                    snapshot(content.readRevision)
                    draftPage(command, content)
                } else {
                    val content = backend.read(access, command.key, command.offset, command.limit)
                    if (content.message.key != command.key) invalidBackend()
                    snapshot(content.readRevision)
                    messagePage(command, content)
                }
            }
            is MailCommand.ReadAttachment -> {
                val page = backend.readAttachment(access, command.key, command.version, command.index, command.offset, command.limit)
                val bytes = page.bytesCopy()
                val size = page.attachment.size ?: invalidBackend()
                val end = page.offset + bytes.size
                val next = end.takeIf { it < size }
                if (page.key != command.key || page.version != command.version || page.index != command.index ||
                    page.offset != command.offset || bytes.size > command.limit || size !in 0L..MailAttachmentLimits.MAX_READ_BYTES.toLong() ||
                    bytes.size != minOf(command.limit.toLong(), size - page.offset).toInt() ||
                    page.nextOffset != next || page.attachment.sha256?.matches(Regex("[0-9a-f]{64}")) != true
                ) invalidBackend()
                snapshot(page.readRevision)
                budget.requireFits(MailResultJson.key(page.key) + mapOf(
                    "subject" to page.subject, "version" to page.version,
                    "attachment" to MailResultJson.attachment(page.attachment, page.index),
                    "byte_offset" to page.offset, "next_byte_offset" to next,
                    "data_base64" to Base64.getEncoder().encodeToString(bytes),
                ))
            }
            is MailCommand.Application, is MailCommand.Mutate -> throw MailBackendException("invalid_read")
        }
    }

    suspend fun prepare(command: MailCommand.Mutate, access: MailAccess): PreparedMailOperation {
        requireScope(command, access)
        return backend.prepare(access, command.mutation)
    }

    fun mutationReceipt(receipt: MailMutationReceipt): Map<String, Any?> =
        budget.requireFits(MailResultJson.receipt(receipt))

    suspend fun readFingerprint(command: MailCommand, allowedAccountIds: Set<String>): String {
        val access = MailAccess(allowedAccountIds)
        requireScope(command, access)
        return if (command.isTargetedRead()) readForDisclosure(command, access).second
            else MailLocalPreview.readFingerprint(command, allowedAccountIds)
    }

    suspend fun localPreview(
        command: MailCommand,
        prepared: PreparedMailOperation?,
        allowedAccountIds: Set<String>,
        folderRouteLabel: (String, String) -> String = { source, destination -> "From $source to $destination" },
    ): McpLocalPreview {
        val access = MailAccess(allowedAccountIds)
        requireScope(command, access)
        // These are local approval labels, never a remote read or recursive coordinator call.
        val accounts = backend.listAccounts(access)
        if (accounts.any { it.id !in allowedAccountIds }) invalidBackend()
        val accountLabels = accounts.associate { account ->
            val name = account.name.trim()
            account.id to if (name.isEmpty() || name == account.email) account.email else name + " (" + account.email + ")"
        }
        val accountId = command.accountIds.singleOrNull()
        if (accountId != null && accountId !in accountLabels) throw MailBackendException("account_not_found")
        val targetKey = command.targetKey()
        val targetRead = if (command.isTargetedRead()) readForDisclosure(command, access) else null
        val target = targetKey?.let { backend.describeTarget(access, it) }
        val needsFolders = command is MailCommand.FolderSettings || command is MailCommand.Search && command.query.folderId != null ||
            command is MailCommand.Mutate && (prepared?.summary?.source != null || prepared?.summary?.destinationFolderId != null)
        val folders = when {
            target != null && targetKey != null -> mapOf(targetKey.folderId to target.folderName)
            needsFolders && accountId != null -> backend.listFolders(access, accountId).associate { it.id to it.name }
            else -> emptyMap()
        }
        val attachment = targetRead?.first?.get("attachment") as? Map<*, *>
        val attachmentName = (attachment?.get("name") ?: attachment?.get("content_type")) as? String
        return MailLocalPreview.create(command, prepared, allowedAccountIds,
            MailPreviewLabels(accountLabels, folders, targetRead?.first?.get("subject") as? String, targetRead?.second,
                attachmentName), folderRouteLabel)
    }

    private fun messagePage(command: MailCommand.Read, content: MailContent): Map<String, Any?> {
        validateBodyPage(command, content.bodyOffset, content.body)
        val fixed = MailResultJson.summary(content.message) + mapOf(
            "cc" to MailResultJson.addresses(content.cc), "bcc" to MailResultJson.addresses(content.bcc),
            "body_format" to content.format.name.lowercase(Locale.ROOT),
            "download_complete" to content.complete, "version" to content.version, "download_version" to content.downloadVersion,
            "body_offset" to content.bodyOffset,
            "attachment_offset" to command.attachmentOffset, "attachment_count" to content.attachments.size,
        )
        return pager.body(
            content.body, content.bodyOffset, content.nextBodyOffset,
            content.attachments,
            command.attachmentOffset, command.attachmentLimit, MailResultJson::attachment,
        ) { text, nextBody, attachments, nextAttachment ->
            fixed + mapOf("body" to text, "next_body_offset" to nextBody,
                "attachments" to attachments, "next_attachment_offset" to nextAttachment)
        }
    }

    private fun draftPage(command: MailCommand.Read, content: MailDraftContent): Map<String, Any?> {
        validateBodyPage(command, content.bodyOffset, content.body)
        val fixed = MailResultJson.key(content.key) + mapOf(
            "version" to content.version, "identity_index" to content.identityIndex,
            "subject" to content.subject, "to" to MailResultJson.addresses(content.to),
            "cc" to MailResultJson.addresses(content.cc), "bcc" to MailResultJson.addresses(content.bcc),
            // Body is the authored plaintext, even when the selected outgoing format is HTML.
            "body_format" to "plain", "format" to content.format.name.lowercase(Locale.ROOT),
            "body_offset" to content.bodyOffset,
            "attachment_offset" to command.attachmentOffset, "attachment_count" to content.attachments.size,
        )
        return pager.body(
            content.body, content.bodyOffset, content.nextBodyOffset,
            content.attachments,
            command.attachmentOffset, command.attachmentLimit, MailResultJson::attachment,
        ) { text, nextBody, attachments, nextAttachment ->
            fixed + mapOf("body" to text, "next_body_offset" to nextBody,
                "attachments" to attachments, "next_attachment_offset" to nextAttachment)
        }
    }

    private fun validateBodyPage(command: MailCommand.Read, offset: Int, body: String) {
        if (offset != command.offset || body.codePointCount(0, body.length) > command.limit) invalidBackend()
    }

    private fun requireScope(command: MailCommand, access: MailAccess) {
        if (!access.accountIds.containsAll(command.accountIds)) throw MailBackendException("account_not_permitted")
    }

    private fun invalidBackend(): Nothing = throw MailBackendException("invalid_backend_result")
}
