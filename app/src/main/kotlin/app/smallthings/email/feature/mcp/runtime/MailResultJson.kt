package app.smallthings.email.feature.mcp.runtime

import app.smallthings.email.feature.mcp.backend.MailAccount
import app.smallthings.email.feature.mcp.backend.MailAddress
import app.smallthings.email.feature.mcp.backend.MailAttachment
import app.smallthings.email.feature.mcp.backend.MailFolder
import app.smallthings.email.feature.mcp.backend.MailKey
import app.smallthings.email.feature.mcp.backend.MailMutationReceipt
import app.smallthings.email.feature.mcp.backend.MailSummary
import java.util.Locale

internal object MailResultJson {
    fun key(value: MailKey): Map<String, Any?> = mapOf(
        "account_id" to value.accountId,
        "folder_id" to value.folderId.toString(),
        "message_id" to value.messageId.toString(),
    )

    fun address(value: MailAddress): Map<String, Any?> = buildMap {
        put("email", value.email)
        // The input contract uses an optional string, not an explicit null display name.
        if (value.name != null) put("name", value.name)
    }

    fun addresses(values: List<MailAddress>): List<Map<String, Any?>> = values.map(::address)

    fun account(value: MailAccount): Map<String, Any?> = mapOf(
        "account_id" to value.id, "name" to value.name, "email" to value.email,
        "identities" to value.identities.map { identity ->
            address(identity.address) + ("identity_index" to identity.index)
        },
    )

    fun folder(value: MailFolder): Map<String, Any?> = mapOf(
        "folder_id" to value.id.toString(), "name" to value.name,
        "type" to value.type.lowercase(Locale.ROOT), "unread" to value.unread,
        "configured_roles" to value.configuredRoles, "is_local_only" to value.isLocalOnly,
        "can_delete_immediately" to value.canDeleteImmediately,
    )

    fun summary(value: MailSummary): Map<String, Any?> = key(value.key) + mapOf(
        "subject" to value.subject, "from" to addresses(value.from), "to" to addresses(value.to),
        "date_ms" to value.date, "read" to value.read, "starred" to value.starred,
        "has_attachments" to value.hasAttachments,
    )

    fun attachment(value: MailAttachment, index: Int): Map<String, Any?> = buildMap {
        put("index", index)
        if (value.name != null) put("name", value.name)
        put("content_type", value.contentType)
        put("size_bytes", value.size)
        if (value.sha256 != null) put("sha256", value.sha256)
    }

    fun receipt(value: MailMutationReceipt): Map<String, Any?> = buildMap {
        put("status", value.status)
        if (value.message != null) put("message", key(value.message))
        if (value.version != null) put("version", value.version)
        value.matches?.let { matches ->
            put("account_id", matches.accountId)
            put("folder_id", matches.folderId.toString())
            put("cached_message_ids", matches.cachedMessageIds.map(Long::toString))
            put("matched_count", matches.matchedCount)
            put("unresolved_in_slice", matches.unresolvedInSlice)
            put("truncated", matches.truncated)
        }
        if (value.outboxMessageId != null) put("outbox_message_id", value.outboxMessageId.toString())
    }
}
