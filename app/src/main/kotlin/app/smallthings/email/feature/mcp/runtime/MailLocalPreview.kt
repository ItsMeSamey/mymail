package app.smallthings.email.feature.mcp.runtime

import app.smallthings.email.feature.mcp.backend.MailAddress
import app.smallthings.email.feature.mcp.backend.MailAttachmentEdit
import app.smallthings.email.feature.mcp.backend.MailBackendException
import app.smallthings.email.feature.mcp.backend.MailKey
import app.smallthings.email.feature.mcp.backend.MailMutation
import app.smallthings.email.feature.mcp.backend.PreparedMailOperation
import app.smallthings.email.feature.mcp.policy.Capability
import app.smallthings.email.feature.mcp.protocol.McpJson
import app.smallthings.email.feature.mcp.tools.MailCommand
import app.smallthings.email.feature.mcp.ui.McpLocalPreview
import app.smallthings.email.feature.mcp.ui.McpUiAttachment
import app.smallthings.email.feature.mcp.ui.McpUiOperationKind
import java.security.MessageDigest

internal class MailPreviewLabels(
    accounts: Map<String, String>,
    folders: Map<Long, String> = emptyMap(),
    val targetSubject: String? = null,
    val targetReadFingerprint: String? = null,
    val attachmentName: String? = null,
) {
    val accounts = accounts.toMap()
    private val folders = folders.toMap()
    fun account(id: String): String = accounts[id] ?: throw MailBackendException("account_not_found")
    fun folder(id: Long): String = folders[id] ?: throw MailBackendException("folder_not_found")
    override fun toString(): String = "MailPreviewLabels(<private local metadata>)"
}

internal fun MailCommand.targetKey(): MailKey? = when (this) {
    is MailCommand.Read -> key
    is MailCommand.ReadAttachment -> key
    else -> null
}

internal fun MailCommand.isTargetedRead() = targetKey() != null || this is MailCommand.FolderSettings

/** Local-only approval content. It is never returned by operations.status or any MCP tool. */
internal object MailLocalPreview {
    fun readFingerprint(
        command: MailCommand,
        allowedAccountIds: Set<String>,
        targetReadRevision: String? = null,
        targetResult: Map<String, Any?>? = null,
    ): String {
        requireRead(command, allowedAccountIds)
        if (command.isTargetedRead()) {
            if (targetReadRevision?.matches(Regex("[0-9a-f]{64}")) != true || targetResult == null) invalid()
        } else if (targetReadRevision != null || targetResult != null) invalid()
        // List/search approval authorizes this bounded query over current authorized accounts.
        // A targeted read authorizes the exact account/message snapshot instead.
        val value = McpJson.encode(mapOf(
            "domain" to if (command.isTargetedRead()) "email-mcp-target-read-v2" else "email-mcp-read-v1",
            "command" to command.canonicalCommand,
            "account_ids" to allowedAccountIds.sorted(),
        ) + if (command.isTargetedRead()) mapOf(
            "target_revision" to targetReadRevision, "target_result" to targetResult,
        ) else emptyMap(),
            canonical = true)
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        val hex = "0123456789abcdef"
        return buildString(bytes.size * 2) {
            bytes.forEach { byte ->
                val number = byte.toInt() and 255
                append(hex[number ushr 4])
                append(hex[number and 15])
            }
        }
    }

    fun create(
        command: MailCommand,
        prepared: PreparedMailOperation?,
        allowedAccountIds: Set<String>,
        labels: MailPreviewLabels,
        folderRouteLabel: (String, String) -> String,
    ): McpLocalPreview {
        if (command !is MailCommand.Mutate) {
            if (prepared != null) invalid()
            requireRead(command, allowedAccountIds)
            val fingerprint = if (command.isTargetedRead()) {
                labels.targetReadFingerprint?.takeIf { it.matches(Regex("[0-9a-f]{64}")) } ?: invalid()
            } else readFingerprint(command, allowedAccountIds)
            return McpLocalPreview(
                fingerprint = fingerprint,
                kind = McpUiOperationKind.READ,
                subject = labels.targetSubject,
                targetDescriptions = readTargets(command, allowedAccountIds, labels),
            )
        }
        if (!allowedAccountIds.containsAll(command.accountIds)) invalid()
        val snapshot = prepared ?: invalid()
        // Preparation and preview must use the same typed mutation instance, not an unrelated snapshot.
        if (snapshot.mutation !== command.mutation || snapshot.summary.accountId != command.mutation.accountId) invalid()
        val summary = snapshot.summary
        if (command.mutation is MailMutation.SendDraft &&
            (summary.from == null || summary.to.isEmpty() && summary.cc.isEmpty() && summary.bcc.isEmpty())
        ) invalid()
        val targets = buildList {
            val sourceFolder = summary.source?.let { labels.folder(it.folderId) }
            val destinationFolder = summary.destinationFolderId?.let(labels::folder)
            if (sourceFolder != null && destinationFolder != null) {
                add(folderRouteLabel(sourceFolder, destinationFolder))
            } else if (sourceFolder != null) {
                add(sourceFolder)
            } else if (destinationFolder != null) {
                add(destinationFolder)
            }
            val mutation = command.mutation
            if (mutation is MailMutation.SyncAccount) add(labels.account(mutation.accountId))
            if (mutation is MailMutation.CreateFolder) add(mutation.name)
            if (mutation is MailMutation.EditDraftAttachment) {
                val changed = summary.changedAttachment ?: invalid()
                val action = if (mutation.edit is MailAttachmentEdit.Add) "Add attachment: " else "Remove attachment: "
                add(action + (changed.name ?: changed.contentType))
            }
            if (mutation is MailMutation.SetFlag) {
                add(when (mutation.flag) {
                    app.smallthings.email.feature.mcp.backend.MailFlag.READ ->
                        if (mutation.value) "Mark as read" else "Mark as unread"
                    app.smallthings.email.feature.mcp.backend.MailFlag.STARRED ->
                        if (mutation.value) "Add star" else "Remove star"
                })
            }
        }
        return McpLocalPreview(
            fingerprint = snapshot.fingerprint,
            kind = when (val mutation = command.mutation) {
                is MailMutation.CreateFromMessage -> McpUiOperationKind.CREATE_DRAFT
                is MailMutation.SaveDraft -> if (mutation.existing == null) McpUiOperationKind.CREATE_DRAFT else McpUiOperationKind.UPDATE_DRAFT
                is MailMutation.SendDraft -> McpUiOperationKind.SEND
                is MailMutation.EditDraftAttachment -> McpUiOperationKind.UPDATE_DRAFT
                is MailMutation.SetFlag -> McpUiOperationKind.EDIT_MESSAGES
                is MailMutation.Move, is MailMutation.Spam -> McpUiOperationKind.MOVE
                is MailMutation.SetFolderSetting -> McpUiOperationKind.EDIT_FOLDER_SETTINGS
                is MailMutation.SyncAccount -> McpUiOperationKind.SYNC_ACCOUNT
                is MailMutation.CreateFolder -> McpUiOperationKind.CREATE_FOLDER
                is MailMutation.Copy, is MailMutation.ControllerRequest -> McpUiOperationKind.EDIT_MESSAGES
                is MailMutation.Archive -> McpUiOperationKind.ARCHIVE
                is MailMutation.Trash -> McpUiOperationKind.TRASH
                is MailMutation.PermanentDelete -> McpUiOperationKind.PERMANENT_DELETE
            },
            from = listOfNotNull(summary.from).map(::address),
            to = summary.to.map(::address),
            cc = summary.cc.map(::address),
            bcc = summary.bcc.map(::address),
            subject = summary.subject,
            body = summary.body,
            attachments = summary.attachments.map {
                // Prepared MIME inspection records decoded byte counts; never invent a zero size.
                val size = it.size?.takeIf { count -> count >= 0 } ?: invalid()
                McpUiAttachment(it.name ?: it.contentType, size, it.sha256)
            },
            targetDescriptions = targets,
        )
    }

    private fun requireRead(command: MailCommand, allowedAccountIds: Set<String>) {
        if (command.capability != Capability.READ || command is MailCommand.Mutate ||
            !allowedAccountIds.containsAll(command.accountIds)
        ) invalid()
    }

    private fun readTargets(
        command: MailCommand,
        allowedAccountIds: Set<String>,
        labels: MailPreviewLabels,
    ): List<String> = buildList {
        when (command) {
            is MailCommand.StorageUsage -> add("Measure storage used by permitted accounts")
            is MailCommand.ListAccounts -> {
                add("List accounts")
                addAll(allowedAccountIds.mapNotNull(labels.accounts::get).sorted())
            }
            is MailCommand.FolderSettings -> add("Read settings for " + labels.folder(command.folderId))
            is MailCommand.ListFolders -> add("List folders in " + labels.account(command.accountId))
            is MailCommand.Search -> {
                val scope = command.query.folderId?.let(labels::folder) ?: labels.account(command.accountId)
                add("Search " + scope)
                command.query.text?.takeIf { it.isNotBlank() }?.let { add("Search: " + it) }
                add("Up to " + command.query.limit + " messages")
            }
            is MailCommand.Read -> {
                add((if (command.draft) "Read draft in " else "Read message in ") + labels.folder(command.key.folderId))
                add("Up to " + command.limit + " characters")
                add("Attachment details")
            }
            is MailCommand.ReadAttachment -> {
                add("Read attachment in " + labels.folder(command.key.folderId))
                add(labels.attachmentName ?: invalid())
                add("Up to " + command.limit + " bytes from byte offset " + command.offset)
            }
            is MailCommand.Application, is MailCommand.Mutate -> invalid()
        }
    }

    private fun address(value: MailAddress): String =
        value.name?.takeIf { it.isNotBlank() }?.let { it + " <" + value.email + ">" } ?: value.email

    private fun invalid(): Nothing = throw MailBackendException("invalid_prepared_operation")
}
