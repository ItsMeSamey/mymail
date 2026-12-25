package app.smallthings.email.feature.mcp.runtime

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.smallthings.email.feature.mcp.android.McpEndpoint
import app.smallthings.email.feature.mcp.api.McpAppNavigation
import app.smallthings.email.feature.mcp.api.McpAppNavigationException
import app.smallthings.email.feature.mcp.api.McpAppSettings
import app.smallthings.email.feature.mcp.api.McpPreparedNavigation
import app.smallthings.email.feature.mcp.api.McpSettingException
import app.smallthings.email.feature.mcp.backend.MailAccount
import app.smallthings.email.feature.mcp.backend.MailAddress
import app.smallthings.email.feature.mcp.backend.MailAttachment
import app.smallthings.email.feature.mcp.backend.MailAttachmentEdit
import app.smallthings.email.feature.mcp.backend.MailBackendException
import app.smallthings.email.feature.mcp.backend.MailFolder
import app.smallthings.email.feature.mcp.backend.MailKey
import app.smallthings.email.feature.mcp.backend.MailMutation
import app.smallthings.email.feature.mcp.backend.MailMutationReceipt
import app.smallthings.email.feature.mcp.backend.MailSummary
import app.smallthings.email.feature.mcp.backend.MailTextPages
import app.smallthings.email.feature.mcp.backend.PreparedMailOperation
import app.smallthings.email.feature.mcp.policy.Capability
import app.smallthings.email.feature.mcp.protocol.McpJson
import app.smallthings.email.feature.mcp.protocol.McpWire
import app.smallthings.email.feature.mcp.tools.MailCommand
import app.smallthings.email.feature.mcp.ui.McpLocalPreview
import app.smallthings.email.feature.mcp.ui.McpUiAttachment
import app.smallthings.email.feature.mcp.ui.McpUiOperationKind
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import org.koin.mp.KoinPlatform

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

/** Leaves room for the coordinator's durable operation/status wrapper, without duplicating mail text. */
internal class MailResultBudget(private val payloadBytes: Int = 10 * 1024) {
    init { require(payloadBytes in 256..10 * 1024) }

    fun fits(payload: Map<String, Any?>) = remaining(payload, measureWire = false) >= 0

    /** Bytes for escaped text and its numeric cursor. The probe already includes "" and one digit. */
    fun prefixRoom(probe: Map<String, Any?>) = remaining(probe, measureWire = true) + 1

    private fun remaining(payload: Map<String, Any?>, measureWire: Boolean): Int {
        val room = payloadBytes - McpJson.encode(payload).toByteArray(Charsets.UTF_8).size
        if (room < 0) return -1
        val wrapped = mapOf(
            "operation_id" to "o".repeat(128),
            "request_id" to "r".repeat(128),
            "status" to "succeeded",
            "result" to payload,
        )
        return try {
            // Every character of this otherwise valid 128-byte JSON-RPC id needs six escaped bytes.
            val wire = McpWire.response("\u0000".repeat(128), McpWire.toolResult("Email operation completed.", wrapped))
            if (measureWire) minOf(room, McpJson.RESPONSE_BYTES - wire.toByteArray(Charsets.UTF_8).size) else room
        } catch (_: IllegalArgumentException) {
            -1
        }
    }

    fun requireFits(payload: Map<String, Any?>): Map<String, Any?> {
        if (!fits(payload)) throw MailBackendException("result_too_large")
        return payload
    }
}

/** Pure result pagination. A nonempty page always advances its cursor. */
internal class MailReadPager(private val budget: MailResultBudget) {
    fun <T> indexed(
        records: List<T>,
        offset: Int,
        limit: Int,
        value: (T) -> Map<String, Any?>,
        payload: (List<Map<String, Any?>>, Int?) -> Map<String, Any?>,
    ): Map<String, Any?> {
        if (offset < 0 || limit !in 1..25) throw MailBackendException("invalid_page")
        val selected = mutableListOf<Map<String, Any?>>()
        val end = minOf(records.size.toLong(), offset.toLong() + limit).toInt()
        var cursor = offset
        while (cursor < end) {
            val candidate = selected + value(records[cursor])
            val next = (cursor + 1).takeIf { it < records.size }
            if (!budget.fits(payload(candidate, next))) {
                if (selected.isEmpty()) throw MailBackendException("result_too_large")
                break
            }
            selected += candidate.last()
            cursor++
        }
        return budget.requireFits(payload(selected, cursor.takeIf { it < records.size }))
    }

    fun body(
        text: String,
        bodyOffset: Int,
        nextBodyOffset: Int?,
        attachments: List<MailAttachment>,
        attachmentOffset: Int,
        attachmentLimit: Int,
        fixed: Map<String, Any?>,
    ): Map<String, Any?> {
        if (bodyOffset < 0 || attachmentOffset < 0 || attachmentLimit !in 1..25) {
            throw MailBackendException("invalid_page")
        }
        try {
            McpJson.validUnicode(text)
        } catch (_: IllegalArgumentException) {
            throw MailBackendException("invalid_mail_content")
        }
        val points = text.codePointCount(0, text.length)
        val endOffset = bodyOffset.toLong() + points
        if (endOffset > Int.MAX_VALUE || (nextBodyOffset != null && nextBodyOffset.toLong() != endOffset) ||
            (points == 0 && nextBodyOffset != null)
        ) throw MailBackendException("invalid_backend_page")
        fun payload(body: String, next: Int?, rows: List<Map<String, Any?>>, cursor: Int?) =
            fixed + mapOf("body" to body, "next_body_offset" to next,
                "attachments" to rows, "next_attachment_offset" to cursor)
        val minimum = if (points <= 1 || attachmentOffset >= attachments.size) text
            else text.substring(0, text.offsetByCodePoints(0, 1))
        val minimumNext = if (points <= 1) nextBodyOffset else bodyOffset + 1
        val selected = mutableListOf<Map<String, Any?>>()
        var attachmentCursor = attachmentOffset
        val attachmentEnd = minOf(attachments.size.toLong(), attachmentOffset.toLong() + attachmentLimit).toInt()
        while (attachmentCursor < attachmentEnd) {
            val candidate = selected + MailResultJson.attachment(attachments[attachmentCursor], attachmentCursor)
            val next = (attachmentCursor + 1).takeIf { it < attachments.size }
            if (!budget.fits(payload(minimum, minimumNext, candidate, next)) &&
                !budget.fits(payload(text, nextBodyOffset, candidate, next))
            ) {
                if (selected.isEmpty()) throw MailBackendException("result_too_large")
                break
            }
            selected += candidate.last()
            attachmentCursor++
        }
        val nextAttachment = attachmentCursor.takeIf { it < attachments.size }
        // The final null cursor can make the complete body smaller than a truncated page.
        val whole = payload(text, nextBodyOffset, selected, nextAttachment)
        if (budget.fits(whole)) return whole
        if (points < 2) throw MailBackendException("result_too_large")
        val room = budget.prefixRoom(payload("", 0, selected, nextAttachment))
        if (room < 2) throw MailBackendException("result_too_large")
        val page = MailTextPages.jsonPrefix(text, bodyOffset, room)
        return budget.requireFits(payload(page.text, page.nextOffset, selected, nextAttachment))
    }
}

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

/** The owner resolves each typed target. No caller-controlled intents or preference-store access. */
internal class McpApplicationTools(
    private val settings: McpAppSettings,
    private val navigation: McpAppNavigation,
    val heldFolders: McpHeldFolderTools? = null,
) {
    private val budget = MailResultBudget()

    suspend fun prepareNavigation(command: MailCommand.Application): McpPreparedNavigation? {
        return try {
            when (val action = command.action) {
                is MailCommand.AppAction.Open ->
                    navigation.prepare(action.screen, command.accountId, action.folderId, action.messageId)
                is MailCommand.AppAction.SetReaderFormat ->
                    navigation.prepareReaderFormat(action.key.accountId, action.key.folderId, action.key.messageId, action.format)
                else -> null
            }
        } catch (failure: McpAppNavigationException) {
            throw MailBackendException(failure.code)
        }
    }

    fun fingerprint(command: MailCommand.Application, prepared: McpPreparedNavigation?): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(command.canonicalCommand.toByteArray(Charsets.UTF_8))
        if (prepared != null) {
            digest.update(0.toByte())
            digest.update(prepared.revision.toByteArray(Charsets.UTF_8))
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private inline fun <T> setting(action: () -> T): T = try {
        action()
    } catch (failure: McpSettingException) {
        throw MailBackendException(failure.reason.wireName)
    } catch (_: IllegalArgumentException) {
        throw MailBackendException("invalid_setting")
    }

    suspend fun read(command: MailCommand.Application): Map<String, Any?> {
        val result: Map<String, Any?> = when (val action = command.action) {
            is MailCommand.AppAction.Keys -> {
                val all = setting { settings.keys(command.accountId) }.distinct().sorted()
                val page = all.drop(action.offset).take(action.limit)
                val next = action.offset.toLong() + page.size
                mapOf("keys" to page, "next_offset" to next.takeIf { it < all.size })
            }
            is MailCommand.AppAction.Describe -> {
                val definition = setting { settings.describe(command.accountId, action.key) }
                buildMap {
                    put("key", action.key)
                    put("scope", if (command.accountId == null) "application" else "account")
                    put("type", definition.kind.wireName)
                    put("writable", definition.writable)
                    definition.description?.let { put("description", it) }
                    definition.choices?.let { put("choices", it) }
                    definition.range?.let {
                        put("minimum", it.first)
                        put("maximum", it.last)
                    }
                    definition.maxLength?.let { put("max_length", it) }
                }
            }
            is MailCommand.AppAction.Get -> mapOf("key" to action.key, "value" to setting { settings.read(command.accountId, action.key) })
            else -> throw MailBackendException("invalid_read")
        }
        return budget.requireFits(result)
    }

    fun write(command: MailCommand.Application, commit: (() -> String) -> String): Map<String, Any?> {
        val action = command.action as? MailCommand.AppAction.Set ?: throw MailBackendException("invalid_operation")
        val value = setting { settings.write(command.accountId, action.key, action.value, commit) }
        return budget.requireFits(mapOf("key" to action.key, "value" to value, "delivery" to "accepted"))
    }
}

/** Default WorkManager constructor; persisted mail operations must never be automatically retried. */
class McpOperationWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val id = inputData.getString(OPERATION_ID)?.takeIf { Regex("[0-9a-f]{64}").matches(it) }
            ?: return Result.failure()
        return try {
            KoinPlatform.getKoin().get<McpEndpoint>().runOperation(id)
            Result.success()
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            // STARTED recovery is UNKNOWN. READY can be reconciled on the next explicit provider use.
            Result.failure()
        }
    }

    companion object {
        internal const val OPERATION_ID = "operation_id"
    }
}
