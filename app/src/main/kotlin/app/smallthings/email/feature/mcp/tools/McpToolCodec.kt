package app.smallthings.email.feature.mcp.tools

import app.smallthings.email.compat.legacy.mailstore.FolderSetting
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mcp.api.McpReaderFormat
import app.smallthings.email.feature.mcp.backend.MailAddress
import app.smallthings.email.feature.mcp.backend.MailAttachmentEdit
import app.smallthings.email.feature.mcp.backend.MailAttachmentLimits
import app.smallthings.email.feature.mcp.backend.MailBodyFormat
import app.smallthings.email.feature.mcp.backend.MailBodyMode
import app.smallthings.email.feature.mcp.backend.MailFlag
import app.smallthings.email.feature.mcp.backend.MailKey
import app.smallthings.email.feature.mcp.backend.MailComposeMode
import app.smallthings.email.feature.mcp.backend.MailMutation
import app.smallthings.email.feature.mcp.backend.MailQuery
import app.smallthings.email.feature.mcp.protocol.McpJson
import java.math.BigDecimal
import java.util.Base64
import java.util.Locale

object McpToolCodec {
    fun parse(name: String, arguments: Map<String, Any?>): McpCommand {
        val definition = McpToolCatalog.find(name) ?: throw McpToolInputException("unknown_tool")
        // The wire parser also bounds the complete JSON-RPC envelope.
        if (McpJson.encode(arguments).toByteArray(Charsets.UTF_8).size > McpJson.INPUT_BYTES) invalid()
        if (!definition.properties.keys.containsAll(arguments.keys) || !arguments.keys.containsAll(definition.required)) invalid()
        val a = Arguments(arguments)
        when (name) {
            "connection.request" -> return McpCommand.RequestConnection(a.header("label", 80, empty = false))
            "connection.claim" -> return McpCommand.ClaimConnection(a.id("request_id"), a.secret("proof"))
            "operations.status" -> return McpCommand.OperationStatus(a.secret("connection_token"), a.operation(required = true)!!)
        }
        return parseMail(name, definition, arguments, a.secret("connection_token"),
            a.operation(required = definition.capability != app.smallthings.email.feature.mcp.policy.Capability.READ))
    }

    /** Trusted local journal replay only. The returned command has no credential or authority. */
    internal fun restoreMail(canonicalCommand: String): MailCommand {
        val root = try {
            McpJson.parseObject(canonicalCommand)
        } catch (_: Exception) {
            invalid()
        }
        if (root.keys != setOf("name", "arguments")) invalid()
        val name = root["name"] as? String ?: invalid()
        val definition = McpToolCatalog.find(name) ?: invalid()
        if (definition.capability == null) invalid()
        val raw = root["arguments"] as? Map<*, *> ?: invalid()
        if (raw.keys.any { it !is String }) invalid()
        @Suppress("UNCHECKED_CAST")
        val arguments = raw as Map<String, Any?>
        val transportFields = setOf("connection_token", "operation_id")
        if (arguments.keys.any { it in transportFields } ||
            !(definition.properties.keys - transportFields).containsAll(arguments.keys) ||
            !arguments.keys.containsAll(definition.required - transportFields)) invalid()
        val restored = parseMail(name, definition, arguments, token = null, operation = null)
        if (restored.canonicalCommand != canonicalCommand) invalid()
        return restored
    }

    private fun parseMail(
        name: String, definition: McpToolDefinition, arguments: Map<String, Any?>,
        token: String?, operation: String?,
    ): MailCommand {
        val a = Arguments(arguments)
        fun canonical(): String = McpJson.encode(mapOf("name" to name, "arguments" to a.normalized), canonical = true)
        when (name) {
            "settings.list", "settings.describe", "settings.get", "settings.set", "navigation.open" -> {
                val accountId = if ("account_id" in arguments) a.id("account_id") else null
                val action = when (name) {
                    "settings.list" -> MailCommand.AppAction.Keys(
                        a.integer("offset", 0, Int.MAX_VALUE, default = 0), a.integer("limit", 1, 25, default = 25),
                    )
                    "settings.describe" -> MailCommand.AppAction.Describe(a.id("key"))
                    "settings.get" -> MailCommand.AppAction.Get(a.id("key"))
                    "settings.set" -> MailCommand.AppAction.Set(a.id("key"), a.header("value", 2048))
                    else -> {
                        val screen = a.choice("screen", listOf("home", "settings", "account_settings", "folder_settings", "folder",
                            "message", "reply", "reply_all", "draft"))
                        val folder = a.decimal("folder_id", optional = true)
                        val message = a.decimal("message_id", optional = true)
                        if ((screen !in setOf("home", "settings")) != (accountId != null)) invalid()
                        if ((screen !in setOf("home", "settings", "account_settings")) != (folder != null)) invalid()
                        if ((screen in setOf("message", "reply", "reply_all", "draft")) != (message != null)) invalid()
                        MailCommand.AppAction.Open(screen, folder, message)
                    }
                }
                return MailCommand.Application(token, operation, definition.capability ?: invalid(), accountId, action, canonical())
            }
            "messages.set_reader_format" -> {
                val key = a.key()
                val format = a.choice("format", McpReaderFormat.entries.map { it.wireName })
                val action = MailCommand.AppAction.SetReaderFormat(key, McpReaderFormat.entries.single { it.wireName == format })
                return MailCommand.Application(token, operation, definition.capability ?: invalid(), key.accountId, action, canonical())
            }
            "folders.list_held_actions", "folders.discard_held_action" -> {
                val account = a.id("account_id")
                val folder = requireNotNull(a.decimal("folder_id"))
                val action = if (name == "folders.list_held_actions") {
                    MailCommand.AppAction.Held.ListPage(folder, a.decimal("after_id", optional = true) ?: 0L,
                        a.integer("limit", 1, 25, default = 25))
                } else {
                    val id = requireNotNull(a.decimal("held_id"))
                    val revision = a.header("expected_revision", 44)
                    if (!Regex("[A-Za-z0-9+/]{42}[AEIMQUYcgkosw048]=").matches(revision)) invalid()
                    MailCommand.AppAction.Held.Discard(folder, id, revision)
                }
                return MailCommand.Application(token, operation, requireNotNull(definition.capability), account, action, canonical())
            }
            "storage.usage" -> {
                // Omission preserves the command hash of existing scoped reads and their receipts.
                val appView = "view" in arguments && a.choice("view", listOf("accounts", "app")) == "app"
                return MailCommand.StorageUsage(token, operation, canonical(), appView)
            }
            "accounts.list" -> {
                val offset = a.integer("offset", 0, Int.MAX_VALUE, default = 0)
                val limit = a.integer("limit", 1, 25, default = 25)
                return MailCommand.ListAccounts(token, operation, offset, limit, canonical())
            }
            "folders.get_settings" -> {
                val account = a.id("account_id")
                val folder = a.decimal("folder_id")!!
                return MailCommand.FolderSettings(token, operation, account, folder, canonical())
            }
            "folders.list" -> {
                val account = a.id("account_id")
                val offset = a.integer("offset", 0, Int.MAX_VALUE, default = 0)
                val limit = a.integer("limit", 1, 25, default = 25)
                return MailCommand.ListFolders(token, operation, account, offset, limit, canonical())
            }
            "messages.search" -> {
                val account = a.id("account_id")
                val folder = a.decimal("folder_id", optional = true)
                val query = a.optionalHeader("query", 512)
                val before = a.decimal("before_id", optional = true)
                val limit = a.integer("limit", 1, 25, default = 25)
                return MailCommand.Search(token, operation, account, MailQuery(folder, query, before, limit), canonical())
            }
            "attachments.read" -> {
                val key = a.key()
                val version = a.version()
                val index = a.integer("attachment_index", 0, MailAttachmentLimits.MAX_INDEX)
                val offset = a.integer("byte_offset", 0, MailAttachmentLimits.MAX_READ_BYTES, default = 0)
                val limit = a.integer("byte_limit", 1, MailAttachmentLimits.MAX_CHUNK_BYTES,
                    default = MailAttachmentLimits.MAX_CHUNK_BYTES)
                return MailCommand.ReadAttachment(token, operation, key, version, index, offset, limit, canonical())
            }
            "messages.read", "drafts.read" -> {
                val key = a.key()
                val offset = a.integer("body_offset", 0, Int.MAX_VALUE, default = 0)
                val limit = a.integer("body_limit", 1, 2048, default = 2048)
                val attachmentOffset = a.integer("attachment_offset", 0, Int.MAX_VALUE, default = 0)
                val attachmentLimit = a.integer("attachment_limit", 1, 25, default = 25)
                return MailCommand.Read(token, operation, key, offset, limit, name == "drafts.read",
                    attachmentOffset, attachmentLimit, canonical())
            }
        }
        val mutation = when (name) {
            "messages.set_flag" -> {
                val key = a.key()
                val flag = when (a.choice("flag", listOf("read", "starred"))) {
                    "read" -> MailFlag.READ
                    else -> MailFlag.STARRED
                }
                MailMutation.SetFlag(key, flag, a.boolean("value"))
            }
            "messages.move" -> {
                val key = a.key()
                val hasId = "destination_folder_id" in arguments
                val hasRole = "destination_role" in arguments
                if (hasId && hasRole) throw McpToolInputException("conflicting_destination")
                if (!hasId && !hasRole) throw McpToolInputException("destination_required")
                if (hasId) MailMutation.Move(key, a.decimal("destination_folder_id")!!) else {
                    val roles = FolderRole.entries.filter { it != FolderRole.OUTBOX }
                    val roleName = a.choice("destination_role", roles.map { it.name.lowercase(Locale.ROOT) })
                    MailMutation.Move(key, FolderRole.valueOf(roleName.uppercase(Locale.ROOT)))
                }
            }
            "messages.copy" -> MailMutation.Copy(a.key(), a.decimal("destination_folder_id")!!)
            "messages.spam" -> MailMutation.Spam(a.key())
            "folders.set_setting" -> {
                val key = a.choice("key", FolderSetting.entries.map { it.key })
                MailMutation.SetFolderSetting(a.id("account_id"), a.decimal("folder_id")!!, a.version(),
                    FolderSetting.entries.single { it.key == key }, a.boolean("value"))
            }
            "folders.create" -> MailMutation.CreateFolder(a.id("account_id"), a.header("name", 255, empty = false))
            "accounts.sync" -> MailMutation.SyncAccount(a.id("account_id"))
            "folders.refresh" -> MailMutation.RefreshFolders(a.id("account_id"))
            "folders.sync" -> MailMutation.SyncFolder(a.id("account_id"), a.decimal("folder_id")!!)
            "messages.download_complete" -> MailMutation.DownloadComplete(a.key(), a.id("download_version"))
            "messages.search_remote" -> MailMutation.SearchRemote(
                a.id("account_id"), a.decimal("folder_id")!!, a.header("query", 512, empty = false),
                a.optionalTrue("include_matches"),
            )
            "messages.archive" -> MailMutation.Archive(a.key())
            "messages.trash" -> MailMutation.Trash(a.key())
            "messages.delete_permanently" -> MailMutation.PermanentDelete(a.key())
            "drafts.create_from_message" -> {
                val mode = when (a.choice("mode", listOf("reply", "reply_all", "forward"))) {
                    "reply" -> MailComposeMode.REPLY
                    "reply_all" -> MailComposeMode.REPLY_ALL
                    else -> MailComposeMode.FORWARD
                }
                MailMutation.CreateFromMessage(a.key(), a.id("expected_version"), mode, a.body())
            }
            "drafts.add_attachment", "drafts.remove_attachment" -> {
                val key = a.key()
                val version = a.version()
                val edit = if (name == "drafts.add_attachment") a.attachment()
                    else MailAttachmentEdit.Remove(a.integer("attachment_index", 0, MailAttachmentLimits.MAX_INDEX))
                MailMutation.EditDraftAttachment(key, version, edit)
            }
            "drafts.send" -> MailMutation.SendDraft(a.key(), a.id("expected_version"))
            "drafts.create", "drafts.update" -> {
                val update = name == "drafts.update"
                val existing = if (update) a.key() else null
                val account = existing?.accountId ?: a.id("account_id")
                val version = if (update) a.id("expected_version") else null
                val identity = a.integer("identity_index", 0, 1000, default = if (update) null else 0)
                val subject = a.header("subject", 998)
                val to = a.addresses("to")
                val cc = a.addresses("cc", defaultEmpty = !update)
                val bcc = a.addresses("bcc", defaultEmpty = !update)
                if (to.size + cc.size + bcc.size > 100) invalid()
                val body = a.body()
                val format = when (a.choice("format", listOf("plain", "html"))) {
                    "plain" -> MailBodyFormat.PLAIN
                    else -> MailBodyFormat.HTML
                }
                val mode = when (a.choice("body_mode", listOf("replace", "append"), default = if (update) null else "replace")) {
                    "replace" -> MailBodyMode.REPLACE
                    else -> MailBodyMode.APPEND
                }
                if (!update && mode != MailBodyMode.REPLACE) invalid()
                MailMutation.SaveDraft(account, existing, version, identity, subject, to, cc, bcc, body, format, mode)
            }
            else -> throw McpToolInputException("unknown_tool")
        }
        return MailCommand.Mutate(token, operation, definition.capability ?: invalid(), mutation, canonical())
    }

    private class Arguments(private val values: Map<String, Any?>) {
        val normalized = linkedMapOf<String, Any?>()

        fun secret(name: String): String {
            val value = string(name, 64)
            if (!Regex("[0-9a-f]{64}").matches(value)) invalid()
            return value
        }

        fun operation(required: Boolean): String? {
            if (!values.containsKey("operation_id") && !required) return null
            val value = string("operation_id", 128)
            if (!Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}").matches(value)) invalid()
            return value
        }

        fun version(): String = header("expected_version", 64).also {
            if (!Regex("[0-9a-f]{64}").matches(it)) invalid()
        }

        fun attachment(): MailAttachmentEdit.Add {
            val name = header("name", MailAttachmentLimits.MAX_NAME_BYTES, empty = false)
            if (!MailAttachmentLimits.validName(name)) invalid()
            val rawType = header("content_type", MailAttachmentLimits.MAX_CONTENT_TYPE_BYTES, empty = false)
            val contentType = rawType.lowercase(Locale.ROOT)
            if (!MailAttachmentLimits.validContentType(contentType)) invalid()
            normalized["content_type"] = contentType
            val data = string("data_base64", MailAttachmentLimits.MAX_BASE64_CHARS)
            val decoded = try {
                Base64.getDecoder().decode(data)
            } catch (_: IllegalArgumentException) {
                invalid()
            }
            if (decoded.size > MailAttachmentLimits.MAX_CHUNK_BYTES || Base64.getEncoder().encodeToString(decoded) != data) invalid()
            normalized["data_base64"] = data
            return MailAttachmentEdit.Add(name, contentType, decoded)
        }

        fun id(name: String): String = header(name, 128, empty = false)

        fun key(): MailKey = MailKey(id("account_id"), decimal("folder_id")!!, decimal("message_id")!!)

        fun header(name: String, bytes: Int, empty: Boolean = true): String {
            val value = string(name, bytes)
            checkHeader(value, empty)
            normalized[name] = value
            return value
        }

        fun optionalHeader(name: String, bytes: Int): String? {
            if (!values.containsKey(name)) {
                return null
            }
            return header(name, bytes)
        }

        fun decimal(name: String, optional: Boolean = false): Long? {
            if (!values.containsKey(name) && optional) {
                return null
            }
            val text = string(name, 19)
            if (!Regex("[1-9][0-9]{0,18}").matches(text)) invalid()
            val value = text.toLongOrNull() ?: invalid()
            normalized[name] = value.toString()
            return value
        }

        fun integer(name: String, minimum: Int, maximum: Int, default: Int? = null): Int {
            val value = if (!values.containsKey(name)) {
                default ?: invalid()
            } else {
                val number = values[name] as? BigDecimal ?: invalid()
                try {
                    number.intValueExact()
                } catch (_: ArithmeticException) {
                    invalid()
                }
            }
            if (value !in minimum..maximum) invalid()
            normalized[name] = value
            return value
        }

        fun optionalTrue(name: String): Boolean {
            if (name !in values) return false
            val value = values[name] as? Boolean ?: invalid()
            if (value) normalized[name] = true
            return value
        }

        fun boolean(name: String): Boolean {
            val value = values[name] as? Boolean ?: invalid()
            normalized[name] = value
            return value
        }

        fun choice(name: String, options: List<String>, default: String? = null): String {
            val maxBytes = options.maxOf { it.toByteArray(Charsets.UTF_8).size }
            val value = if (!values.containsKey(name)) default ?: invalid() else string(name, maxBytes)
            if (value !in options) invalid()
            normalized[name] = value
            return value
        }

        fun body(): String {
            val value = string("body", 8192)
            if ('\u0000' in value) invalid()
            normalized["body"] = value
            return value
        }

        fun addresses(name: String, defaultEmpty: Boolean = false): List<MailAddress> {
            val raw = if (!values.containsKey(name) && defaultEmpty) emptyList<Any?>() else values[name] as? List<*> ?: invalid()
            if (raw.size > 100) invalid()
            val result = raw.map {
                val address = it as? Map<*, *> ?: invalid()
                if (address.keys.any { key -> key != "email" && key != "name" } || !address.containsKey("email")) invalid()
                val email = boundedString(address["email"], 320)
                checkHeader(email, empty = false)
                // Exact mailbox semantics and account-specific rules are checked by the mail engine.
                val displayName = if (address.containsKey("name")) {
                    boundedString(address["name"], 256).also { text -> checkHeader(text, empty = true) }
                } else null
                MailAddress(email, displayName)
            }
            normalized[name] = result.map { address ->
                buildMap<String, Any?> {
                    put("email", address.email)
                    if (address.name != null) put("name", address.name)
                }
            }
            return result
        }

        private fun string(name: String, bytes: Int): String = boundedString(values[name], bytes)
    }

    private fun checkHeader(value: String, empty: Boolean) {
        if ((!empty && value.isBlank()) || value.any { it.code < 32 || it.code in 127..159 }) invalid()
    }

    private fun boundedString(value: Any?, bytes: Int): String {
        val text = value as? String ?: invalid()
        if (text.length > bytes || text.toByteArray(Charsets.UTF_8).size > bytes) invalid()
        var index = 0
        while (index < text.length) {
            val char = text[index++]
            if (char.isHighSurrogate()) {
                if (index == text.length || !text[index++].isLowSurrogate()) invalid()
            } else if (char.isLowSurrogate()) {
                invalid()
            }
        }
        return text
    }

    private fun invalid(): Nothing = throw McpToolInputException()
}
