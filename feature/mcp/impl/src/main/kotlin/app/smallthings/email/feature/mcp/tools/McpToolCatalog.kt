package app.smallthings.email.feature.mcp.tools

import app.smallthings.email.compat.legacy.mailstore.FolderSetting
import app.smallthings.email.feature.mcp.api.McpReaderFormat
import app.smallthings.email.feature.mcp.backend.MailAttachmentLimits
import app.smallthings.email.feature.mcp.policy.Capability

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
) {
    fun asJson(): Map<String, Any?> = mapOf(
        "name" to name,
        "description" to description,
        "inputSchema" to mapOf(
            "type" to "object", "properties" to properties,
            "required" to required.toList(), "additionalProperties" to false,
        ),
        "annotations" to mapOf(
            "readOnlyHint" to readOnly, "destructiveHint" to destructive,
            "idempotentHint" to idempotent, "openWorldHint" to !readOnly,
        ),
    )
}

/** Entries are separately pageable to stay below Control's full-envelope byte limit. */
object McpToolCatalog {
    private fun string(max: Int, description: String? = null): Map<String, Any?> =
        buildMap {
            put("type", "string")
            put("maxLength", max)
            if (description != null) put("description", description)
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
    private val account = linkedMapOf("account_id" to identifier)
    private val key = account + mapOf("folder_id" to decimal, "message_id" to decimal)
    private val version = string(64) + mapOf("pattern" to "^[0-9a-f]{64}$")
    private val attachmentSelection = mapOf("attachment_index" to integer(0, MailAttachmentLimits.MAX_INDEX))
    private val attachmentKey = key + mapOf("expected_version" to version)
    private val authoring = linkedMapOf(
        "identity_index" to integer(0, 1000),
        "subject" to string(998),
        "to" to addresses, "cc" to addresses, "bcc" to addresses,
        "body" to string(8192, "Authored plain text; at most 8 KiB UTF-8 per call. Never rendered draft HTML."),
        "format" to choice("plain", "html"),
        "body_mode" to choice("replace", "append"),
    )
    private fun tool(
        name: String, description: String, fields: Map<String, Map<String, Any?>>,
        required: Set<String>, capability: Capability? = null, bootstrap: Boolean = false,
        readOnly: Boolean = true, destructive: Boolean = false, idempotent: Boolean = readOnly,
    ) = McpToolDefinition(name, capability, bootstrap, fields, required, description, readOnly, destructive, idempotent)
    private fun mail(
        name: String, description: String, fields: Map<String, Map<String, Any?>>,
        required: Set<String>, capability: Capability = Capability.READ,
        destructive: Boolean = false,
    ) = tool(
        name, description, connection + fields,
        setOf("connection_token") + required + if (capability == Capability.READ) emptySet() else setOf("operation_id"),
        capability, readOnly = capability == Capability.READ, destructive = destructive,
        // Only reads claim protocol-level idempotence. Writes also require durable operation IDs.
        idempotent = capability == Capability.READ,
    )
    val entries: List<McpToolDefinition> = listOf(
        tool("connection.request", "Request a connection for local approval.", mapOf("label" to string(80)),
            setOf("label"), bootstrap = true, readOnly = false, idempotent = false),
        tool("connection.claim", "Claim an approved connection once. Store the returned secret.",
            mapOf("request_id" to identifier, "proof" to secret), setOf("request_id", "proof"),
            bootstrap = true, readOnly = false, idempotent = false),
        tool("operations.status", "Check an operation without repeating it.",
            connection, connection.keys),
        mail("settings.list", "List supported application settings or settings for one account.", account + page, emptySet()),
        mail("settings.get", "Read one setting using a key from settings.list.",
            account + mapOf("key" to identifier), setOf("key")),
        mail("settings.set", "Set one supported application or account setting.",
            account + mapOf("key" to identifier, "value" to string(2048)), setOf("key", "value"), Capability.APPLICATION),
        mail("navigation.open", "Request a foreground screen. Folder settings requires account_id and folder_id. Opening a message, reply, reply-all, or existing draft requires account_id, folder_id, and message_id.",
            key + mapOf("screen" to choice("home", "settings", "account_settings", "folder_settings", "folder", "message", "reply", "reply_all", "draft")),
            setOf("screen"), Capability.APPLICATION),
        mail("accounts.list", "List permitted accounts in stable ID order.", page, emptySet()),
        mail("folders.list", "List folders in stable ID order.", account + page, account.keys),
        mail("folders.get_settings", "Read the supported settings and current revision of one folder.",
            account + mapOf("folder_id" to decimal), account.keys + "folder_id"),
        mail("folders.set_setting", "Change one folder setting at the expected revision. Returns saved or unchanged with the committed version.",
            account + mapOf("folder_id" to decimal, "expected_version" to version,
                "key" to choice(*FolderSetting.entries.map { it.key }.toTypedArray()), "value" to mapOf("type" to "boolean")),
            account.keys + setOf("folder_id", "expected_version", "key", "value"), Capability.APPLICATION),
        mail("folders.create", "Create one regular IMAP folder. Reports created, already_exists, or rejected. Use folders.refresh to update the local list.",
            account + mapOf("name" to string(255)), setOf("account_id", "name"), Capability.APPLICATION),
        mail("folders.refresh", "Request an account folder-list refresh in the background.",
            account, account.keys, Capability.APPLICATION),
        mail("folders.sync", "Request synchronization of one remote folder. Acceptance does not report sync completion.",
            account + mapOf("folder_id" to decimal), account.keys + "folder_id", Capability.APPLICATION),
        mail("messages.download_complete", "Use download_version from messages.read to request its complete remote message. accepted acknowledges queueing; already_complete needs no fetch.",
            key + mapOf("download_version" to version), key.keys + "download_version", Capability.APPLICATION),
        mail("messages.search_remote", "Queue a search and cache matches under account limits. With include_matches, " +
            "poll operation status for the IMAP search outcome and cached local IDs among the first 50 distinct matches. " +
            "This mode only reads. Check unresolved_in_slice and truncated. Provider failure or a stale target returns a reason without IDs.",
            account + mapOf("folder_id" to decimal, "query" to string(512), "include_matches" to mapOf("type" to "boolean")), account.keys + setOf("folder_id", "query"),
            Capability.APPLICATION),
        mail("messages.search", "Search locally stored mail.",
            account + mapOf("folder_id" to decimal, "query" to string(512),
                "before_id" to decimal, "limit" to integer(1, 25)), account.keys),
        mail("messages.read", "Read stored mail with body and attachment metadata pages.",
            key + mapOf(
                "body_offset" to (integer(0, Int.MAX_VALUE) + mapOf("description" to "Unicode codepoint offset.")),
                "body_limit" to (integer(1, 2048) + mapOf("description" to "Maximum Unicode codepoints.")),
                "attachment_offset" to (integer(0, Int.MAX_VALUE) + mapOf("description" to "Zero-based attachment metadata offset.")),
                "attachment_limit" to (integer(1, 25) + mapOf("description" to "Maximum attachment metadata records.")),
            ), key.keys),
        mail("drafts.read", "Read authored draft text, attachment metadata and version.",
            key + mapOf(
                "body_offset" to (integer(0, Int.MAX_VALUE) + mapOf("description" to "Unicode codepoint offset.")),
                "body_limit" to (integer(1, 2048) + mapOf("description" to "Maximum Unicode codepoints.")),
                "attachment_offset" to (integer(0, Int.MAX_VALUE) + mapOf("description" to "Zero-based attachment metadata offset.")),
                "attachment_limit" to (integer(1, 25) + mapOf("description" to "Maximum attachment metadata records.")),
            ), key.keys),
        mail("attachments.read",
            "Read decoded local attachment bytes in standard base64 pages. Use the index and version from the message or draft.",
            attachmentKey + attachmentSelection + mapOf(
                "byte_offset" to integer(0, MailAttachmentLimits.MAX_READ_BYTES),
                "byte_limit" to integer(1, MailAttachmentLimits.MAX_CHUNK_BYTES),
            ), attachmentKey.keys + attachmentSelection.keys),
        mail("drafts.add_attachment", "Add a file of at most 4 KiB to the specified draft version.",
            attachmentKey + mapOf(
                "name" to string(MailAttachmentLimits.MAX_NAME_BYTES),
                "content_type" to string(MailAttachmentLimits.MAX_CONTENT_TYPE_BYTES),
                "data_base64" to string(MailAttachmentLimits.MAX_BASE64_CHARS, "Canonical standard base64, including padding."),
            ), attachmentKey.keys + setOf("name", "content_type", "data_base64"), Capability.DRAFT_WRITE),
        mail("drafts.remove_attachment", "Remove a regular attachment from the specified draft version.",
            attachmentKey + attachmentSelection, attachmentKey.keys + attachmentSelection.keys,
            Capability.DRAFT_WRITE, destructive = true),
        mail("messages.set_flag", "Set read or starred state.",
            key + mapOf("flag" to choice("read", "starred"), "value" to mapOf("type" to "boolean")),
            key.keys + setOf("flag", "value"), Capability.MESSAGE_MODIFY),
        mail("messages.move", "Move mail to an ordinary folder in the same account.",
            key + mapOf("destination_folder_id" to decimal), key.keys + "destination_folder_id",
            Capability.MESSAGE_MODIFY, destructive = true),
        mail("messages.copy", "Copy mail to a remote folder in the same account.",
            key + mapOf("destination_folder_id" to decimal), key.keys + "destination_folder_id",
            Capability.MESSAGE_MODIFY),
        mail("messages.spam", "Move mail to the account's Spam folder.",
            key, key.keys, Capability.MESSAGE_MODIFY, destructive = true),
        mail("messages.archive", "Archive mail.", key, key.keys, Capability.MESSAGE_MODIFY, destructive = true),
        mail("messages.trash", "Move mail to Trash.", key, key.keys, Capability.TRASH, destructive = true),
        mail("messages.delete_permanently", "Permanently delete mail.", key, key.keys,
            Capability.PERMANENT_DELETE, destructive = true),
        mail("drafts.create_from_message", "Create a threaded reply, reply-all or forward draft from fully downloaded mail.",
            key + mapOf("expected_version" to identifier, "mode" to choice("reply", "reply_all", "forward"),
                "body" to authoring.getValue("body")),
            key.keys + setOf("expected_version", "mode", "body"), Capability.DRAFT_WRITE),
        mail("drafts.create", "Create a plain-text-authored draft. Existing attachments cannot be supplied.",
            account + authoring + mapOf("body_mode" to choice("replace")),
            account.keys + setOf("subject", "to", "body", "format"), Capability.DRAFT_WRITE),
        mail("drafts.update", "Replace draft authoring fields or append text at the expected version. Retains attachments.",
            key + authoring + mapOf("expected_version" to identifier),
            key.keys + authoring.keys + "expected_version", Capability.DRAFT_WRITE, destructive = true),
        mail("drafts.send", "Queue the exact draft version for sending, subject to local policy.",
            key + mapOf("expected_version" to identifier), key.keys + "expected_version",
            Capability.SEND, destructive = true),
        mail("messages.set_reader_format", "Select plain or HTML for the exact message in the active foreground reader. " +
            "The selection applies only to the current reader session. format_requested acknowledges the request.",
            key + mapOf("format" to choice(*McpReaderFormat.entries.map { it.wireName }.toTypedArray())),
            key.keys + "format", Capability.APPLICATION),
    )
    fun find(name: String): McpToolDefinition? = entries.firstOrNull { it.name == name }
}
