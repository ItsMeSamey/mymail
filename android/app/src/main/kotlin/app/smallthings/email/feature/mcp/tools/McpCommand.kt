package app.smallthings.email.feature.mcp.tools

import app.smallthings.email.compat.legacy.mailstore.FolderSetting
import app.smallthings.email.core.preference.network.StorageLimitKey
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mcp.api.McpReaderFormat
import app.smallthings.email.feature.mcp.backend.MailAttachmentLimits
import app.smallthings.email.feature.mcp.backend.MailKey
import app.smallthings.email.feature.mcp.backend.MailMutation
import app.smallthings.email.feature.mcp.backend.MailQuery
import app.smallthings.email.feature.mcp.policy.Capability

/** These objects contain credentials or mail content. Never log their properties. */
sealed class McpCommand {
    final override fun toString(): String = "McpCommand(<redacted>)"

    class RequestConnection(val label: String) : McpCommand()
    class ClaimConnection(val requestId: String, val proof: String) : McpCommand()
    class OperationStatus(val connectionToken: String, val operationId: String) : McpCommand()
}

sealed class MailCommand(
    val connectionToken: String?,
    val operationId: String?,
    val capability: Capability,
    accountIds: Set<String>,
    /** Validated normalized arguments, without transport secrets or the operation ID. */
    val canonicalCommand: String,
) : McpCommand() {
    val accountIds: Set<String> = java.util.Collections.unmodifiableSet(LinkedHashSet(accountIds))

    sealed interface AppAction {
        class Keys(val offset: Int, val limit: Int) : AppAction
        class Describe(val key: String) : AppAction
        class Get(val key: String) : AppAction
        class Set(val key: String, val value: String) : AppAction
        sealed class Held(val folderId: Long) : AppAction {
            class ListPage(folderId: Long, val afterId: Long, val limit: Int) : Held(folderId)
            class Discard(folderId: Long, val id: Long, val revision: String) : Held(folderId)
        }
        class Open(val screen: String, val folderId: Long?, val messageId: Long?) : AppAction
        class SetReaderFormat(val key: MailKey, val format: McpReaderFormat) : AppAction
    }

    class Application(
        token: String?, operation: String?, capability: Capability,
        val accountId: String?, val action: AppAction, canonical: String,
    ) : MailCommand(token, operation, capability, setOfNotNull(accountId), canonical)

    class StorageUsage(token: String?, operationId: String?, canonical: String, val appView: Boolean = false) :
        MailCommand(token, operationId, Capability.READ, emptySet(), canonical)

    class ListAccounts(
        token: String?, operationId: String?, val offset: Int, val limit: Int, canonical: String,
    ) :
        MailCommand(token, operationId, Capability.READ, emptySet(), canonical)

    class FolderSettings(
        token: String?, operationId: String?, val accountId: String, val folderId: Long, canonical: String,
    ) : MailCommand(token, operationId, Capability.READ, setOf(accountId), canonical)

    class ListFolders(
        token: String?, operationId: String?, val accountId: String,
        val offset: Int, val limit: Int, canonical: String,
    ) : MailCommand(token, operationId, Capability.READ, setOf(accountId), canonical)

    class Search(
        token: String?, operationId: String?, val accountId: String, val query: MailQuery, canonical: String,
    ) : MailCommand(token, operationId, Capability.READ, setOf(accountId), canonical)

    class Read(
        token: String?, operationId: String?, val key: MailKey,
        val offset: Int, val limit: Int, val draft: Boolean,
        val attachmentOffset: Int, val attachmentLimit: Int, canonical: String,
    ) : MailCommand(token, operationId, Capability.READ, setOf(key.accountId), canonical)

    class ReadAttachment(
        token: String?, operationId: String?, val key: MailKey, val version: String,
        val index: Int, val offset: Int, val limit: Int, canonical: String,
    ) : MailCommand(token, operationId, Capability.READ, setOf(key.accountId), canonical)

    class Mutate(
        token: String?, operationId: String?, capability: Capability,
        val mutation: MailMutation, canonical: String,
    ) : MailCommand(token, operationId, capability, setOf(mutation.accountId), canonical)
}

/** Only fixed, non-content-bearing codes are exposed to the peer. */
class McpToolInputException(val code: String = "invalid_arguments") : IllegalArgumentException(code)


/** These global preferences may release recoverable content across all accounts. */
internal fun MailCommand.Application.changesGlobalMailCacheTarget(): Boolean {
    val setting = action as? MailCommand.AppAction.Set ?: return false
    if (accountId != null) return false
    val key = StorageLimitKey.fromKey(setting.key)
    return key?.isMailCacheTarget == true || key == StorageLimitKey.RENDERED_MESSAGES || key == StorageLimitKey.EXPIRED_PREVIEWS
}

class McpToolDefinition internal constructor(
    val name: String,
    val capability: Capability?,
    val bootstrap: Boolean,
    val properties: Map<String, Map<String, Any?>>,
    val required: Set<String>,
    private val description: String,
    private val readOnly: Boolean,
    private val destructive: Boolean,
    private val idempotent: Boolean,
    private val openWorld: Boolean,
    private val exclusiveFields: List<String>,
) {
    fun asJson(): Map<String, Any?> = mapOf(
        "name" to name,
        "description" to description,
        "inputSchema" to buildMap<String, Any?> {
            put("type", "object")
            put("properties", properties)
            put("required", required.toList())
            put("additionalProperties", false)
            if (exclusiveFields.isNotEmpty()) {
                put("oneOf", exclusiveFields.map { mapOf("required" to listOf(it)) })
            }
        },
        "annotations" to mapOf(
            "readOnlyHint" to readOnly, "destructiveHint" to destructive,
            "idempotentHint" to idempotent, "openWorldHint" to openWorld,
        ),
    )
}

/** Entries are separately pageable to stay below Control's full-envelope byte limit. */
object McpToolCatalog {
    private fun string(max: Int, description: String? = null): Map<String, Any?> =
        buildMap {
            put("type", "string")
            put("maxLength", max)
            put("description", listOfNotNull(description, "At most $max UTF-8 bytes.").joinToString(" "))
        }
    private fun integer(min: Int, max: Int) = mapOf<String, Any?>(
        "type" to "integer", "minimum" to min, "maximum" to max,
    )
    private fun choice(vararg options: String) = mapOf<String, Any?>("type" to "string", "enum" to options.toList())
    private val secret = string(64) + mapOf("pattern" to "^[0-9a-f]{64}$")
    private val operation = string(128, "Stable caller-created ID. Reuse only for the identical operation.") +
        mapOf("pattern" to "^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$")
    private val identifier = string(128) + mapOf("minLength" to 1)
    private val decimal = string(19, "Positive 64-bit decimal ID, encoded as a string.") +
        mapOf("pattern" to "^[1-9][0-9]{0,18}$")
    private val address = mapOf<String, Any?>(
        "type" to "object",
        "properties" to mapOf("email" to (string(320) + mapOf("minLength" to 1)), "name" to string(256)),
        "required" to listOf("email"), "additionalProperties" to false,
    )
    private val addresses = mapOf<String, Any?>("type" to "array", "items" to address, "maxItems" to 100)
    private val connection = linkedMapOf("connection_token" to secret, "operation_id" to operation)
    private val page = mapOf("offset" to integer(0, Int.MAX_VALUE), "limit" to integer(1, 25))
    private val account = linkedMapOf(
        "account_id" to (identifier + mapOf("description" to "Account identifier returned by accounts.list.")),
    )
    private val key = account + mapOf(
        "folder_id" to (decimal + mapOf("description" to "Source folder_id from messages.search for this message, or from folders.list for folder actions. Decimal string.")),
        "message_id" to (decimal + mapOf("description" to "Message ID from messages.search. Keep its account_id and folder_id together. Decimal string.")),
    )
    private val version = string(64, "Opaque revision from the corresponding read result.") + mapOf("pattern" to "^[0-9a-f]{64}$")
    private val attachmentSelection = mapOf("attachment_index" to integer(0, MailAttachmentLimits.MAX_INDEX))
    private val attachmentKey = key + mapOf("expected_version" to version)
    private val authoring = linkedMapOf(
        "identity_index" to (integer(0, 1000) + mapOf("description" to "Zero-based sender identity. Creation defaults to 0.")),
        "subject" to string(998),
        "to" to (addresses + mapOf("description" to "To recipients. Across to, cc and bcc, at most 100 recipients.")),
        "cc" to (addresses + mapOf("description" to "Cc recipients. Omit on creation to use an empty list.")),
        "bcc" to (addresses + mapOf("description" to "Bcc recipients. Omit on creation to use an empty list.")),
        "body" to string(8192, "Authored plain text; at most 8 KiB UTF-8 per call. Never rendered draft HTML."),
        "format" to choice("plain", "html"),
        "body_mode" to choice("replace", "append"),
    )
    private fun tool(
        name: String, description: String, fields: Map<String, Map<String, Any?>>,
        required: Set<String>, capability: Capability? = null, bootstrap: Boolean = false,
        readOnly: Boolean = true, destructive: Boolean = false, idempotent: Boolean = readOnly,
        openWorld: Boolean = false, exclusiveFields: List<String> = emptyList(),
    ) = McpToolDefinition(
        name, capability, bootstrap, fields, required, description, readOnly, destructive, idempotent, openWorld, exclusiveFields,
    )
    private fun mail(
        name: String, description: String, fields: Map<String, Map<String, Any?>>,
        required: Set<String>, capability: Capability = Capability.READ,
        destructive: Boolean = false, exclusiveFields: List<String> = emptyList(),
        openWorld: Boolean = capability !in setOf(Capability.READ, Capability.APPLICATION),
    ) = tool(
        name, description, connection + fields,
        setOf("connection_token") + required + if (capability == Capability.READ) emptySet() else setOf("operation_id"),
        capability, readOnly = capability == Capability.READ, destructive = destructive,
        // Only reads claim protocol-level idempotence. Writes also require durable operation IDs.
        idempotent = capability == Capability.READ,
        openWorld = openWorld, exclusiveFields = exclusiveFields,
    )
    val entries: List<McpToolDefinition> = listOf(
        tool("connection.request", "Start a new session for an approved Android app. Keep the returned request_id and proof for connection.claim.", mapOf("label" to string(80)),
            setOf("label"), bootstrap = true, readOnly = false, idempotent = false),
        tool("connection.claim", "Claim the request once from the same approved Android app. Keep the newly issued connection_token private. Each session token is valid for up to 24 hours.",
            mapOf("request_id" to identifier, "proof" to secret), setOf("request_id", "proof"),
            bootstrap = true, readOnly = false, idempotent = false),
        tool("operations.status", "Check the journal state and recorded result for a previously submitted operation without repeating it. Use the original token and operation_id.",
            connection, connection.keys),
        mail("settings.list", "List supported keys in sorted pages. Pass next_offset as offset until next_offset is null. " +
            "Omit account_id for application settings such as theme and remoteImageCacheSizeMiB, or supply one account ID for account settings.",
            account + page, emptySet()),
        mail("settings.describe", "Discover a setting's type, writability and choices, range or text limit. Use a key from settings.list in the same scope.",
            account + mapOf("key" to identifier), setOf("key")),
        mail("settings.get", "Read the current effective value as a string. Use a key from settings.list in the same scope.",
            account + mapOf("key" to identifier), setOf("key")),
        mail("settings.set", "Set one supported preference in the scope selected by account_id. " +
            "Poll for acceptance and the effective value. Application preferences may flush asynchronously. " +
            "A nonzero attachment or offline-message target in MiB permits eviction of existing cached copies across all accounts. " +
            "They can be downloaded again only while the server retains them. Zero disables cleanup. Full access is required. " +
            "Changing subscribed_folders_only can refresh the server folder list. Changing account_check_frequency can reschedule sync.",
            account + mapOf("key" to identifier, "value" to string(2048, "Use settings.describe for accepted values. Send booleans and integers as strings, " +
                "choices as exact tokens, and multi-choice as comma-separated tokens.")),
            setOf("key", "value"), Capability.APPLICATION, destructive = true, openWorld = true),
        mail("navigation.open", "Request a screen or editor. Home/settings take no IDs, account_settings takes account_id, and folder/folder_settings also take folder_id. Message, reply, reply_all and draft take all three IDs. Android may require Email in the foreground.",
            key + mapOf("screen" to choice("home", "settings", "account_settings", "folder_settings", "folder", "message", "reply", "reply_all", "draft")),
            setOf("screen"), Capability.APPLICATION),
        mail("accounts.list", "List configured accounts available to this connection in stable ID order. Continue with next_offset.", page, emptySet()),
        mail("accounts.sync", "Queue inbound synchronization for one approved account’s visible, sync-enabled remote folders. " +
            "A receipt of accepted means queued. Retry with the same operation_id. Use accounts.list and a separate operation per account for a unified refresh.",
            account, account.keys, Capability.APPLICATION, openWorld = true),
        mail("folders.list", "List folder_id, name, type, configured_roles, is_local_only, unread and can_delete_immediately for one account. Use configured_roles to find the account’s Inbox, Trash, Spam or Archive even with custom names. Pass next_offset as offset until null.", account + page, account.keys),
        mail("folders.list_held_actions", "Review a page of held provider actions for one folder. Poll operations.status for actions and next_after_id. Supply next_after_id as after_id with a fresh operation_id, including after empty pages. Legacy actions may receive a stable review key. An unreadable empty-folder action whose original folder is unavailable appears in any existing folder of the account.",
            account + mapOf("folder_id" to decimal, "after_id" to decimal, "limit" to integer(1, 25)), account.keys + "folder_id", Capability.APPLICATION),
        mail("folders.discard_held_action", "Discard one held local queue entry at the exact revision from folders.list_held_actions. Poll for removed, already_absent or changed. A discard preserves local mail and recorded transfers.",
            account + mapOf("folder_id" to decimal, "held_id" to decimal,
                "expected_revision" to (string(44, "Opaque review revision returned by folders.list_held_actions.") + mapOf("pattern" to "^[A-Za-z0-9+/]{42}[AEIMQUYcgkosw048]=$"))),
            account.keys + setOf("folder_id", "held_id", "expected_revision"), Capability.APPLICATION, destructive = true),
        mail("folders.get_settings", "Return one folder’s supported boolean settings and revision for folders.set_setting.",
            account + mapOf("folder_id" to decimal), account.keys + "folder_id"),
        mail("folders.set_setting", "Change one boolean folder setting using the revision from folders.get_settings. Poll for saved or unchanged and the committed revision.",
            account + mapOf("folder_id" to decimal, "expected_version" to version,
                "key" to choice(*FolderSetting.entries.map { it.key }.toTypedArray()), "value" to mapOf("type" to "boolean")),
            account.keys + setOf("folder_id", "expected_version", "key", "value"), Capability.APPLICATION),
        mail("folders.create", "Create one regular IMAP folder using a single name without a hierarchy delimiter. Poll for created, already_exists or rejected. Refresh to update the local list.",
            account + mapOf("name" to string(255)), setOf("account_id", "name"), Capability.APPLICATION, openWorld = true),
        mail("folders.refresh", "Queue a refresh of one account’s remote folder list. Acceptance acknowledges queueing. Use folders.list to inspect the local result.",
            account, account.keys, Capability.APPLICATION, openWorld = true),
        mail("folders.sync", "Queue synchronization of one remote folder. Acceptance acknowledges queueing. Read the local folder afterward to inspect results.",
            account + mapOf("folder_id" to decimal), account.keys + "folder_id", Capability.APPLICATION, openWorld = true),
        mail("messages.download_complete", "Use download_version from messages.read to queue the complete remote message, including attachments. accepted acknowledges queueing. Re-read messages.read before retrieving cached attachments. already_complete queues no fetch.",
            key + mapOf("download_version" to version), key.keys + "download_version", Capability.APPLICATION, openWorld = true),
        mail("messages.search_remote", "Queue a search and cache matches under account limits. With include_matches, " +
            "poll operation status for the IMAP search outcome and cached local IDs among the first 50 distinct matches. " +
            "This mode only reads. Check unresolved_in_slice and truncated. Provider failure or a stale target returns a reason without IDs.",
            account + mapOf("folder_id" to decimal, "query" to string(512), "include_matches" to mapOf("type" to "boolean")), account.keys + setOf("folder_id", "query"),
            Capability.APPLICATION, openWorld = true),
        mail("messages.search", "Search cached subject, sender, To recipients and preview in one account. Omit folder_id to search all its local folders. Omit query or pass an empty string to list mail. Continue with next_before_id.",
            account + mapOf("folder_id" to decimal, "query" to string(512),
                "before_id" to (decimal + mapOf("description" to "Exclusive account-local cursor from next_before_id.")), "limit" to integer(1, 25)), account.keys),
        mail("messages.read", "Read one cached message without changing its read flag. Returns body text, download state and independently paged attachment metadata. Use drafts.read for authored draft text.",
            key + mapOf(
                "body_offset" to (integer(0, Int.MAX_VALUE) + mapOf("description" to "Unicode codepoint offset.")),
                "body_limit" to (integer(1, 2048) + mapOf("description" to "Maximum Unicode codepoints.")),
                "attachment_offset" to (integer(0, Int.MAX_VALUE) + mapOf("description" to "Zero-based attachment metadata offset.")),
                "attachment_limit" to (integer(1, 25) + mapOf("description" to "Maximum attachment metadata records.")),
            ), key.keys),
        mail("drafts.read", "Read a saved draft’s authored plain text, recipients, format, version and attachment metadata. Use the version for updates, attachment edits and send.",
            key + mapOf(
                "body_offset" to (integer(0, Int.MAX_VALUE) + mapOf("description" to "Unicode codepoint offset.")),
                "body_limit" to (integer(1, 2048) + mapOf("description" to "Maximum Unicode codepoints.")),
                "attachment_offset" to (integer(0, Int.MAX_VALUE) + mapOf("description" to "Zero-based attachment metadata offset.")),
                "attachment_limit" to (integer(1, 25) + mapOf("description" to "Maximum attachment metadata records.")),
            ), key.keys),
        mail("attachments.read",
            "Read locally cached attachment bytes as standard base64, up to 4 KiB decoded per page and 8 MiB per attachment. Use the attachment index and version from messages.read or drafts.read. Continue with next_byte_offset until it is null. An uncached part returns attachment_not_downloaded. For an eligible incomplete message, use messages.download_complete first.",
            attachmentKey + attachmentSelection + mapOf(
                "byte_offset" to (integer(0, MailAttachmentLimits.MAX_READ_BYTES) + mapOf("description" to "Zero-based decoded byte offset; defaults to 0.")),
                "byte_limit" to (integer(1, MailAttachmentLimits.MAX_CHUNK_BYTES) + mapOf("description" to "Maximum decoded bytes; defaults to 4096.")),
            ), attachmentKey.keys + attachmentSelection.keys),
        mail("drafts.add_attachment", "Append one file of at most 4 KiB decoded to a saved draft at its current version. Read the draft again before further edits.",
            attachmentKey + mapOf(
                "name" to string(MailAttachmentLimits.MAX_NAME_BYTES),
                "content_type" to string(MailAttachmentLimits.MAX_CONTENT_TYPE_BYTES),
                "data_base64" to string(MailAttachmentLimits.MAX_BASE64_CHARS, "Canonical standard base64, including padding."),
            ), attachmentKey.keys + setOf("name", "content_type", "data_base64"), Capability.DRAFT_WRITE),
        mail("drafts.remove_attachment", "Remove one regular attachment from a saved draft at its current version. Use the zero-based index from drafts.read.",
            attachmentKey + attachmentSelection, attachmentKey.keys + attachmentSelection.keys,
            Capability.DRAFT_WRITE, destructive = true),
        mail("messages.set_flag", "Set read/unread or starred/unstarred on one message. True sets the selected flag and false clears it. saved confirms a local-only change. queued confirms Mail enqueued provider work at local commit.",
            key + mapOf("flag" to choice("read", "starred"), "value" to mapOf("type" to "boolean")),
            key.keys + setOf("flag", "value"), Capability.MESSAGE_MODIFY),
        mail("messages.move", "Move a message within its account. Supply exactly one destination: destination_role for a configured folder or destination_folder_id from folders.list. The receipt confirms the local commit. queued means Mail enqueued provider work. The receipt gives the local destination key in result.message and its revision in result.version. Use that key to read or move again. To recover, move to inbox or the original folder.",
            key + mapOf("destination_folder_id" to decimal,
                "destination_role" to choice(*FolderRole.entries.filter { it != FolderRole.OUTBOX }.map { it.name.lowercase() }.toTypedArray())),
            key.keys, Capability.MESSAGE_MODIFY, destructive = true,
            exclusiveFields = listOf("destination_folder_id", "destination_role")),
        mail("messages.copy", "Copy one message to an eligible remote folder in the same account, retaining the source. Use destination_folder_id from folders.list. Requires provider copy support. queued confirms the local commit and queueing.",
            key + mapOf("destination_folder_id" to decimal), key.keys + "destination_folder_id",
            Capability.MESSAGE_MODIFY),
        mail("messages.spam", "Move one message to the account’s configured Spam folder. To undo, pass the returned result.message key to messages.move. Requires provider move support. queued confirms the local commit and queueing.",
            key, key.keys, Capability.MESSAGE_MODIFY, destructive = true),
        mail("messages.archive", "Move one message to the account’s configured Archive folder. Requires provider move support. queued confirms the local commit and queueing.", key, key.keys, Capability.MESSAGE_MODIFY, destructive = true),
        mail("messages.trash", "Move one message to the account’s configured Trash folder. queued confirms the local commit and queueing. To restore it, pass the returned result.message key to messages.move with destination_role inbox or the original folder ID.", key, key.keys, Capability.TRASH, destructive = true),
        mail("messages.delete_permanently", "For recoverable removal use messages.trash. Permanently delete one message locally when its folders.list row has can_delete_immediately=true. Requires permanent-delete access. deleted confirms local-only deletion. queued confirms Mail enqueued provider work at local deletion.", key, key.keys,
            Capability.PERMANENT_DELETE, destructive = true),
        mail("drafts.create_from_message", "Save a reply, reply-all or forward draft from a fully downloaded message at the version returned by messages.read.",
            key + mapOf("expected_version" to identifier, "mode" to choice("reply", "reply_all", "forward"),
                "body" to authoring.getValue("body")),
            key.keys + setOf("expected_version", "mode", "body"), Capability.DRAFT_WRITE),
        mail("drafts.create", "Save a new unsent draft in the account’s Drafts folder. Supply authored plain text and a plain or HTML output format. Add files after creation with drafts.add_attachment.",
            account + authoring + mapOf("body_mode" to choice("replace")),
            account.keys + setOf("subject", "to", "body", "format"), Capability.DRAFT_WRITE),
        mail("drafts.update", "Save the full set of authoring fields at the version from drafts.read. body_mode selects replace or append for text. Preserves existing attachments and leaves the draft unsent.",
            key + authoring + mapOf("expected_version" to identifier),
            key.keys + authoring.keys + "expected_version", Capability.DRAFT_WRITE, destructive = true),
        mail("drafts.send", "Queue the exact draft version from drafts.read in the Outbox. The saved draft remains. The receipt confirms local queueing. The mail engine handles remote delivery.",
            key + mapOf("expected_version" to identifier), key.keys + "expected_version",
            Capability.SEND, destructive = true),
        mail("messages.set_reader_format", "Select plain or HTML for the exact message in the active foreground reader. " +
            "The selection applies only to the current reader session. format_requested acknowledges the request.",
            key + mapOf("format" to choice(*McpReaderFormat.entries.map { it.wireName }.toTypedArray())),
            key.keys + "format", Capability.APPLICATION),
        mail("storage.usage", "Measure mail_database_bytes and attachment_bytes for accounts available to this connection. " +
            "remote_image_cache_bytes is shared across Email and requires full app approval covering every account. " +
            "An unavailable or out-of-scope category is null. Optional view=app returns package totals across measured volumes " +
            "and logical category estimates. install_volume gives the Android totals shown in Storage. Requires full app approval and a nonempty grant covering every local account. " +
            "data_bytes includes cache_bytes. Unavailable measurements are null.",
            mapOf("view" to choice("accounts", "app")), emptySet()),
    )
    fun find(name: String): McpToolDefinition? = entries.firstOrNull { it.name == name }
}
