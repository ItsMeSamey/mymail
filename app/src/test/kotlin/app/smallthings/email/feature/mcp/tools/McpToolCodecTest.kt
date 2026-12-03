package app.smallthings.email.feature.mcp.tools

import app.smallthings.email.feature.mcp.api.McpReaderFormat
import app.smallthings.email.feature.mcp.backend.MailAttachmentEdit
import app.smallthings.email.feature.mcp.backend.MailAttachmentLimits
import app.smallthings.email.feature.mcp.backend.MailBodyMode
import app.smallthings.email.feature.mcp.backend.MailKey
import app.smallthings.email.feature.mcp.backend.MailMutation
import app.smallthings.email.feature.mcp.protocol.McpJson
import app.smallthings.email.feature.mcp.policy.Capability
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class McpToolCodecTest {
    private val token = "a".repeat(64)
    private val base = mapOf<String, Any?>(
        "connection_token" to token,
        "operation_id" to "caller-operation-1",
        "account_id" to "account-1",
        "folder_id" to "9007199254740993",
        "message_id" to "9223372036854775807",
    )
    private val authoring = mapOf<String, Any?>(
        "identity_index" to 0, "subject" to "Private subject",
        "to" to listOf(mapOf("email" to "recipient@example.invalid")),
        "cc" to emptyList<Any>(), "bcc" to emptyList<Any>(),
        "body" to "private body", "format" to "plain", "body_mode" to "replace",
        "expected_version" to "snapshot-version",
    )

    private fun parse(name: String, arguments: Map<String, Any?>): McpCommand =
        McpToolCodec.parse(name, McpJson.parseObject(McpJson.encode(arguments)))

    private fun rejects(name: String, arguments: Map<String, Any?>) {
        try {
            parse(name, arguments)
            fail("Expected rejected arguments")
        } catch (error: McpToolInputException) {
            assertEquals("invalid_arguments", error.code)
        }
    }

    @Test
    fun expiredPreviewLimitUsesGlobalCleanupAdmissionForNewAndRestoredCommands() {
        val command = parse("settings.set", mapOf(
            "connection_token" to token, "operation_id" to "preview-limit",
            "key" to "expiredPreviewCacheTargetMiB", "value" to "64",
        )) as MailCommand.Application
        assertTrue(command.changesGlobalMailCacheTarget())
        val restored = McpToolCodec.restoreMail(command.canonicalCommand) as MailCommand.Application
        assertTrue(restored.changesGlobalMailCacheTarget())
    }

    @Test
    fun threadedDraftBindsSourceVersionAndRejectsOverrides() {
        val name = "drafts.create_from_message"
        val arguments = base + mapOf("mode" to "reply_all", "body" to "answer", "expected_version" to "source-version")
        val mutation = (parse(name, arguments) as MailCommand.Mutate).mutation as MailMutation.CreateFromMessage
        assertEquals(Long.MAX_VALUE, mutation.key.messageId)
        assertEquals("REPLY_ALL", mutation.mode.name)
        assertEquals("source-version", mutation.expectedVersion)
        rejects(name, arguments - "operation_id")
        rejects(name, arguments - "expected_version")
        rejects(name, arguments + ("to" to emptyList<String>()))
        rejects(name, arguments + ("mode" to "send"))
    }

    @Test
    fun attachmentCallsRequireTypedVersionScopeAndBoundedCanonicalBytes() {
        val target = base + mapOf("expected_version" to "f".repeat(64), "attachment_index" to 1)
        val read = parse("attachments.read", target - "operation_id") as MailCommand.ReadAttachment
        assertEquals(setOf("account-1"), read.accountIds)
        assertEquals(Capability.READ, read.capability)
        assertEquals(1, read.index)
        assertEquals(MailAttachmentLimits.MAX_CHUNK_BYTES, read.limit)
        rejects("attachments.read", target + ("byte_limit" to 4097))
        rejects("attachments.read", target + ("attachment_index" to -1))
        rejects("attachments.read", target + ("expected_version" to "stale"))
        rejects("attachments.read", target + ("path" to "/data/test"))
        rejects("drafts.remove_attachment", target - "operation_id")
        val remove = parse("drafts.remove_attachment", target) as MailCommand.Mutate
        assertEquals(Capability.DRAFT_WRITE, remove.capability)
        assertEquals(1, ((remove.mutation as MailMutation.EditDraftAttachment).edit as MailAttachmentEdit.Remove).index)

        val bytes = ByteArray(MailAttachmentLimits.MAX_CHUNK_BYTES) { it.toByte() }
        val add = (target - "attachment_index") + mapOf(
            "data_base64" to Base64.getEncoder().encodeToString(bytes), "content_type" to "APPLICATION/octet-stream",
            "name" to "Synthetic 📎.bin",
        )
        val command = parse("drafts.add_attachment", add) as MailCommand.Mutate
        val restored = McpToolCodec.restoreMail(command.canonicalCommand) as MailCommand.Mutate
        val edit = (restored.mutation as MailMutation.EditDraftAttachment).edit as MailAttachmentEdit.Add
        assertEquals("application/octet-stream", edit.contentType)
        assertArrayEquals(bytes, edit.bytesCopy())
        assertNull(restored.connectionToken)
        rejects("drafts.add_attachment", add + ("name" to "../outside.bin"))
        rejects("drafts.add_attachment", add + ("content_type" to "multipart/mixed"))
        rejects("drafts.add_attachment", add + ("content_type" to "application/pgp-signature"))
        rejects("drafts.add_attachment", add + ("content_type" to "text/rfc822-headers"))
        rejects("drafts.add_attachment", add + ("content_type" to "text/plain; charset=utf-8"))
        rejects("drafts.add_attachment", add + ("data_base64" to "YQ"))
        rejects("drafts.add_attachment", add + ("data_base64" to "YR=="))
        rejects("drafts.add_attachment", add + ("data_base64" to Base64.getEncoder().encodeToString(bytes + 0.toByte())))
    }

    @Test
    fun authorizationClaimsAreNotArguments() {
        for (name in listOf("user_authorized", "approval", "permissions", "connection_id", "_meta")) {
            rejects("drafts.send", base + mapOf("expected_version" to "version", name to true))
        }
        rejects("connection.request", mapOf("label" to "Agent", "allow_send" to true))
    }

    @Test
    fun databaseKeysPreserveLongPrecisionAndRejectTransportUid() {
        val command = parse("messages.read", base) as MailCommand.Read
        assertEquals(9007199254740993L, command.key.folderId)
        assertEquals(Long.MAX_VALUE, command.key.messageId)
        rejects("messages.read", base + ("folder_id" to 9007199254740993L))
        rejects("messages.read", base + ("message_id" to "9223372036854775808"))
        rejects("messages.read", base + ("folder_id" to "01"))
        rejects("messages.read", (base - "message_id") + ("uid" to "server-uid"))
    }

    @Test
    fun writesRequireStableOperationIdButReadsCanDeferItForAsk() {
        rejects("drafts.send", (base - "operation_id") + ("expected_version" to "version"))
        val read = parse("messages.read", base - "operation_id") as MailCommand.Read
        assertNull(read.operationId)
        rejects("messages.read", base + ("operation_id" to ""))
    }

    @Test
    fun remoteSearchMatchModeIsOptionalAndSurvivesJournalReplay() {
        val args = (base - "message_id") + ("query" to "body only")
        fun command(extra: Map<String, Any?>) = parse("messages.search_remote", args + extra) as MailCommand.Mutate
        val baseline = command(emptyMap())
        assertEquals(baseline.canonicalCommand, command(mapOf("include_matches" to false)).canonicalCommand)
        assertFalse(baseline.canonicalCommand.contains("include_matches"))
        val expanded = command(mapOf("include_matches" to true))
        val replay = McpToolCodec.restoreMail(expanded.canonicalCommand) as MailCommand.Mutate
        assertTrue((replay.mutation as MailMutation.SearchRemote).includeMatches)
        rejects("messages.search_remote", args + ("include_matches" to "true"))
    }

    @Test
    fun folderControllerRequestsAreScopedDurableMutations() {
        val scoped = base - "message_id"
        val cases = listOf(
            "messages.download_complete" to (base + ("download_version" to "a".repeat(64))),
            "accounts.sync" to (scoped - "folder_id"),
            "folders.refresh" to (scoped - "folder_id"),
            "folders.sync" to scoped,
            "messages.search_remote" to (scoped + ("query" to "subject")),
        )
        for ((name, input) in cases) {
            val command = parse(name, input) as MailCommand.Mutate
            assertEquals(Capability.APPLICATION, command.capability)
            assertEquals(setOf("account-1"), command.accountIds)
            assertTrue(command.mutation is MailMutation.ControllerRequest)
            assertEquals(command.canonicalCommand, McpToolCodec.restoreMail(command.canonicalCommand).canonicalCommand)
            rejects(name, input - "operation_id")
            rejects(name, input + ("folder_server_id" to "Inbox"))
        }
        rejects("accounts.sync", scoped)
        rejects("accounts.sync", scoped - "folder_id" - "account_id")
        rejects("messages.search_remote", scoped + ("query" to "  "))
        rejects("messages.search_remote", scoped + ("query" to "query\r\n"))
    }

    @Test
    fun folderSettingWritesBindOneScopedVersionedBoolean() {
        val args = base - "message_id" + mapOf("expected_version" to "a".repeat(64), "key" to "visible", "value" to false)
        for (key in listOf("visible", "in_top_group", "sync_enabled", "push_enabled", "notifications_enabled")) {
            val decoded = parse("folders.set_setting", args + ("key" to key)) as MailCommand.Mutate
            val restored = McpToolCodec.restoreMail(decoded.canonicalCommand) as MailCommand.Mutate
            val mutation = restored.mutation as MailMutation.SetFolderSetting
            assertEquals(setOf("account-1"), restored.accountIds)
            assertEquals(key, (decoded.mutation as MailMutation.SetFolderSetting).setting.key)
            assertEquals(key, mutation.setting.key)
            assertFalse(mutation.value)
            assertEquals(decoded.canonicalCommand, restored.canonicalCommand)
        }
        rejects("folders.set_setting", args + ("key" to "notifications_enabled_extra"))
        rejects("folders.set_setting", args - "operation_id")
        rejects("folders.set_setting", args + ("value" to "false"))
        rejects("folders.set_setting", args + ("key" to "server_id"))
        rejects("folders.set_setting", args + ("expected_version" to "short"))
        val query = parse("folders.get_settings", base - "message_id" - "operation_id") as MailCommand.FolderSettings
        assertEquals(setOf("account-1"), query.accountIds)
    }

    @Test
    fun heldFolderCommandsBindTheOriginalFolderAndOpaqueReviewRevision() {
        val scope = base - "message_id"
        val listing = parse("folders.list_held_actions", scope + mapOf("after_id" to "41", "limit" to 2)) as MailCommand
        assertEquals(setOf("account-1"), listing.accountIds)
        assertEquals(listing.canonicalCommand, McpToolCodec.restoreMail(listing.canonicalCommand).canonicalCommand)
        val revision = java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 0xfb.toByte() })
        val args = scope + mapOf("held_id" to "74", "expected_revision" to revision)
        val discard = parse("folders.discard_held_action", args) as MailCommand
        assertTrue(discard.canonicalCommand.contains(revision))
        assertEquals(setOf("account-1"), discard.accountIds)
        assertEquals(discard.canonicalCommand, McpToolCodec.restoreMail(discard.canonicalCommand).canonicalCommand)
        rejects("folders.discard_held_action", args + ("expected_revision" to "a".repeat(64)))
        rejects("folders.discard_held_action", args - "operation_id")
        rejects("folders.list_held_actions", scope + ("limit" to 26))
    }

    @Test
    fun folderCreationBindsSingleAccountAndNameToDurableOperation() {
        val args = base - "message_id" - "folder_id" + ("name" to "Research 2026")
        val command = parse("folders.create", args) as MailCommand.Mutate
        assertEquals(Capability.APPLICATION, command.capability)
        val replay = McpToolCodec.restoreMail(command.canonicalCommand) as MailCommand.Mutate
        assertEquals(setOf("account-1"), replay.accountIds)
        assertEquals("Research 2026", (replay.mutation as MailMutation.CreateFolder).name)
        rejects("folders.create", args - "operation_id")
        rejects("folders.create", args + ("name" to "one\r\ntwo"))
        rejects("folders.create", args + ("folder_id" to "1"))
    }

    @Test
    fun moveListsAndAcceptsExactlyOneDestination() {
        val move = requireNotNull(McpToolCatalog.find("messages.move"))
        val schema = move.asJson()["inputSchema"] as Map<*, *>
        assertEquals(listOf(mapOf("required" to listOf("destination_folder_id")),
            mapOf("required" to listOf("destination_role"))), schema["oneOf"])
        val roles = listOf("inbox", "sent", "archive", "spam", "trash", "drafts")
        assertEquals(roles.toSet(), (move.properties.getValue("destination_role")["enum"] as List<*>).toSet())
        for (destination in roles.map { mapOf("destination_role" to it) } + mapOf("destination_folder_id" to "42")) {
            val call = parse("messages.move", base + destination) as MailCommand.Mutate
            val restored = McpToolCodec.restoreMail(call.canonicalCommand) as MailCommand.Mutate
            assertEquals(call.canonicalCommand, restored.canonicalCommand)
        }
        for (invalidDestination in listOf(emptyMap(), mapOf("destination_role" to "inbox", "destination_folder_id" to "42"),
            mapOf("destination_role" to "missing"))) {
            val error = runCatching { parse("messages.move", base + invalidDestination) }.exceptionOrNull()
            assertTrue(error is McpToolInputException)
        }
    }

    @Test
    fun copyAndSpamUseLocalMessageKeysAndMutationCapability() {
        val copyArgs = base + ("destination_folder_id" to "1234")
        val copy = parse("messages.copy", copyArgs) as MailCommand.Mutate
        assertEquals(1234L, (copy.mutation as MailMutation.Copy).destinationFolderId)
        assertEquals(Capability.MESSAGE_MODIFY, copy.capability)
        val spam = parse("messages.spam", base) as MailCommand.Mutate
        assertTrue(spam.mutation is MailMutation.Spam)
        assertEquals(Capability.MESSAGE_MODIFY, spam.capability)
        rejects("messages.copy", copyArgs - "operation_id")
        rejects("messages.copy", copyArgs + ("destination_account_id" to "other"))
        rejects("messages.spam", base - "operation_id")
        rejects("messages.spam", base + ("destination_folder_id" to "1234"))
    }

    @Test
    fun draftUpdateRequiresEveryAuthoringField() {
        val fields = listOf("subject", "to", "cc", "bcc", "body", "format", "body_mode", "identity_index", "expected_version")
        for (field in fields) rejects("drafts.update", (base + authoring) - field)
        rejects("drafts.update", base + authoring + ("cc" to null))
        val result = parse("drafts.update", base + authoring) as MailCommand.Mutate
        assertTrue(result.mutation is MailMutation.SaveDraft)
    }

    @Test
    fun draftCreateDefaultsAreCanonicalAndCannotAppendToUnknownDraft() {
        val values = (base - "folder_id" - "message_id") +
            mapOf("subject" to "", "to" to emptyList<Any>(), "body" to "", "format" to "plain")
        val minimal = parse("drafts.create", values) as MailCommand.Mutate
        val explicit = parse("drafts.create", values +
            mapOf("cc" to emptyList<Any>(), "bcc" to emptyList<Any>(), "identity_index" to 0, "body_mode" to "replace")) as MailCommand.Mutate
        assertEquals(minimal.canonicalCommand, explicit.canonicalCommand)
        assertEquals(MailBodyMode.REPLACE, (minimal.mutation as MailMutation.SaveDraft).bodyMode)
        rejects("drafts.create", values + ("body_mode" to "append"))
    }

    @Test
    fun payloadLimitsCountUtf8BytesAndValidateUnicode() {
        parse("drafts.update", base + authoring + ("body" to "a".repeat(8192)))
        rejects("drafts.update", base + authoring + ("body" to "a".repeat(8193)))
        rejects("drafts.update", base + authoring + ("body" to "\u00e9".repeat(4097)))
        rejects("drafts.update", base + authoring + ("body" to "contains\u0000null"))
        try {
            McpToolCodec.parse("connection.request", mapOf("label" to "\ud800"))
            fail("Expected invalid Unicode rejection")
        } catch (_: IllegalArgumentException) {
            // Both the strict JSON layer and the argument layer reject invalid Unicode.
        }
    }

    @Test
    fun headersAndNestedMailboxObjectsCannotInjectFields() {
        rejects("drafts.update", base + authoring + ("subject" to "Subject\r\nBcc: hidden@example.invalid"))
        rejects("drafts.update", base + authoring +
            ("to" to listOf(mapOf("email" to "a@example.invalid", "user_authorized" to true))))
        rejects("drafts.update", base + authoring +
            ("to" to listOf(mapOf("email" to "a@example.invalid\nBcc: b@example.invalid"))))
    }

    @Test
    fun receivedMailHasNoBodyRewriteOperation() {
        rejects("messages.set_flag", base + mapOf("flag" to "read", "value" to true, "body" to "replacement"))
        try {
            parse("messages.update", base + ("body" to "replacement"))
            fail("Expected no received-body rewrite tool")
        } catch (error: McpToolInputException) {
            assertEquals("unknown_tool", error.code)
        }
    }

    @Test
    fun paginationRejectsFractionalOrExcessiveValues() {
        rejects("messages.read", base + ("body_limit" to 2049))
        rejects("messages.read", base + ("attachment_limit" to 26))
        rejects("drafts.read", base + ("attachment_offset" to -1))
        rejects("messages.read", base + ("body_offset" to -1))
        rejects("messages.read", base + ("body_offset" to java.math.BigDecimal("0.5")))
        rejects("messages.search", (base - "folder_id" - "message_id") + ("limit" to 26))
        rejects("messages.read", base + ("body_limit" to "25"))
        rejects("accounts.list", mapOf("connection_token" to token, "limit" to 26))
        rejects("folders.list", mapOf("connection_token" to token, "account_id" to "account-1", "offset" to -1))
    }

    @Test
    fun canonicalCommandsOmitTransportAuthorityAndReplayWithoutCredentials() {
        val command = parse("drafts.update", base + authoring) as MailCommand.Mutate
        assertFalse(command.canonicalCommand.contains(token))
        assertFalse(command.canonicalCommand.contains("connection_token"))
        assertFalse(command.canonicalCommand.contains("operation_id"))
        assertFalse(command.toString().contains("private body"))
        assertFalse(command.toString().contains(token))
        val restored = McpToolCodec.restoreMail(command.canonicalCommand) as MailCommand.Mutate
        assertNull(restored.connectionToken)
        assertNull(restored.operationId)
        assertEquals(command.canonicalCommand, restored.canonicalCommand)
        assertEquals("private body", (restored.mutation as MailMutation.SaveDraft).body)
        val changedTransport = parse("drafts.update", base + authoring +
            mapOf("connection_token" to "b".repeat(64), "operation_id" to "caller-operation-2")) as MailCommand.Mutate
        assertEquals(command.canonicalCommand, changedTransport.canonicalCommand)
    }

    @Test
    fun journalReplayDoesNotAcceptCredentialsOrBootstrapCalls() {
        val malicious = mapOf("name" to "accounts.list", "arguments" to mapOf("connection_token" to token))
        for (value in listOf(malicious, mapOf("name" to "connection.request", "arguments" to mapOf("label" to "Agent")))) {
            try {
                McpToolCodec.restoreMail(McpJson.encode(value, canonical = true))
                fail("Expected invalid replay")
            } catch (_: McpToolInputException) {
                // Replay contains no credentials and grants no access.
            }
        }
    }

    @Test
    fun applicationCommandsPreserveTypedTargetsAndRejectUnexpectedRoutingFields() {
        val reply = parse("navigation.open", base + ("screen" to "reply")) as MailCommand.Application
        val replay = McpToolCodec.restoreMail(reply.canonicalCommand) as MailCommand.Application
        assertNull(replay.connectionToken)
        val target = replay.action as MailCommand.AppAction.Open
        assertEquals("reply", target.screen)
        assertEquals(Long.MAX_VALUE, target.messageId)
        val folderArgs = base - "message_id" + ("screen" to "folder_settings")
        val folder = parse("navigation.open", folderArgs) as MailCommand.Application
        val restored = McpToolCodec.restoreMail(folder.canonicalCommand) as MailCommand.Application
        assertEquals(folder.accountId, restored.accountId)
        assertEquals("folder_settings", (restored.action as MailCommand.AppAction.Open).screen)
        assertEquals(9007199254740993L, (restored.action as MailCommand.AppAction.Open).folderId)
        rejects("navigation.open", folderArgs - "account_id")
        rejects("navigation.open", folderArgs - "folder_id")
        rejects("navigation.open", folderArgs + ("message_id" to "1"))
        rejects("navigation.open", base + ("screen" to "settings"))
        rejects("navigation.open", base - "message_id" + ("screen" to "reply"))
        rejects("navigation.open", base + ("screen" to "intent"))
        val authority = mapOf("connection_token" to token, "operation_id" to "change-setting")
        val app = parse("settings.set", authority + mapOf("key" to "theme", "value" to "dark")) as MailCommand.Application
        assertEquals(emptySet<String>(), app.accountIds)
        assertEquals(Capability.APPLICATION, app.capability)
        rejects("settings.set", authority - "operation_id" + mapOf("key" to "theme", "value" to "dark"))
        rejects("settings.get", authority + mapOf("key" to "theme", "value" to "dark"))
    }

    @Test
    fun readerFormatRequiresAnExactMessageAndReplaysOnlyItsTypedSelection() {
        val name = "messages.set_reader_format"
        val plain = base + ("format" to "plain")
        for (format in McpReaderFormat.entries) {
            val arguments = plain + ("format" to format.wireName)
            val parsed = parse(name, arguments) as MailCommand.Application
            val restored = McpToolCodec.restoreMail(parsed.canonicalCommand) as MailCommand.Application
            val selection = restored.action as MailCommand.AppAction.SetReaderFormat
            assertEquals(Capability.APPLICATION, restored.capability)
            assertEquals(setOf("account-1"), restored.accountIds)
            assertEquals(MailKey("account-1", 9007199254740993L, Long.MAX_VALUE), selection.key)
            assertEquals(format, selection.format)
            assertNull(restored.connectionToken)
            assertNull(restored.operationId)
        }
        for (key in plain.keys) rejects(name, plain - key)
        rejects(name, plain + ("format" to "default"))
        rejects(name, plain + ("format" to "HTML"))
        rejects(name, plain + ("message_id" to "9223372036854775808"))
        rejects(name, plain + ("folder_id" to 9))
        rejects(name, plain + ("message_id" to "0"))
        rejects(name, plain + ("screen" to "message"))
    }

    @Test
    fun settingsDescriptionUsesTheSameAuthorizedAccountScopeAsGettingAValue() {
        val global = mapOf("connection_token" to base.getValue("connection_token"), "key" to "theme")
        val command = parse("settings.describe", global) as MailCommand.Application
        assertEquals(Capability.READ, command.capability)
        assertEquals(emptySet<String>(), command.accountIds)
        assertEquals("theme", (command.action as MailCommand.AppAction.Describe).key)
        val scoped = parse("settings.describe", global + ("account_id" to "account-1")) as MailCommand.Application
        assertEquals(setOf("account-1"), scoped.accountIds)
        rejects("settings.describe", global + ("value" to "dark"))
        rejects("settings.describe", global - "connection_token")
    }

    @Test
    fun settingsWriteAdvertisesPossibleServerSideEffects() {
        val tool = McpToolCatalog.find("settings.set")!!
        val annotations = tool.asJson()["annotations"] as Map<*, *>
        assertEquals(true, annotations["openWorldHint"])
        assertEquals(false, annotations["readOnlyHint"])
    }

    @Test
    fun catalogHasStrictSchemasAndNoRemoteApprovalTools() {
        assertEquals(39, McpToolCatalog.entries.size)
        val storage = parse("storage.usage", mapOf("connection_token" to token)) as MailCommand.StorageUsage
        assertEquals(Capability.READ, storage.capability)
        assertEquals(storage.canonicalCommand, McpToolCodec.restoreMail(storage.canonicalCommand).canonicalCommand)
        assertFalse(storage.appView)
        val whole = parse("storage.usage", mapOf("connection_token" to token, "view" to "app")) as MailCommand.StorageUsage
        assertTrue(whole.appView)
        assertTrue((McpToolCodec.restoreMail(whole.canonicalCommand) as MailCommand.StorageUsage).appView)
        assertFalse(storage.canonicalCommand == whole.canonicalCommand)
        rejects("storage.usage", mapOf("connection_token" to token, "view" to "files"))
        rejects("storage.usage", mapOf("connection_token" to token, "account_id" to "other"))
        assertEquals(listOf("connection.request", "connection.claim"),
            McpToolCatalog.entries.filter { it.bootstrap }.map { it.name })
        for (entry in McpToolCatalog.entries) {
            val schema = entry.asJson()["inputSchema"] as Map<*, *>
            assertEquals(false, schema["additionalProperties"])
            assertTrue(entry.properties.keys.containsAll(entry.required))
            assertFalse(entry.name.contains("approve"))
            assertFalse(entry.properties.containsKey("user_authorized"))
            if (entry.capability != null) assertTrue("connection_token" in entry.required)
        }
        assertEquals(setOf("account_id", "folder_id", "message_id", "connection_token"),
            McpToolCatalog.find("messages.read")!!.required)
    }

    @Test
    fun parsedOperationsKeepIndependentCapabilities() {
        val cases = listOf(
            Triple("drafts.send", base + ("expected_version" to "version"), Capability.SEND),
            Triple("messages.trash", base, Capability.TRASH),
            Triple("messages.delete_permanently", base, Capability.PERMANENT_DELETE),
            Triple("messages.move", base + ("destination_folder_id" to "7"), Capability.MESSAGE_MODIFY),
            Triple("messages.archive", base, Capability.MESSAGE_MODIFY),
            Triple("messages.set_flag", base + mapOf("flag" to "starred", "value" to true), Capability.MESSAGE_MODIFY),
            Triple("drafts.update", base + authoring, Capability.DRAFT_WRITE),
            Triple("messages.read", base, Capability.READ),
            Triple("drafts.read", base, Capability.READ),
        )
        for ((name, arguments, expected) in cases) {
            val command = parse(name, arguments) as MailCommand
            assertEquals(expected, command.capability)
            assertEquals(expected, McpToolCatalog.find(name)!!.capability)
        }
    }

    @Test
    fun escapedBodiesMustAlsoFitJsonArgumentBudget() {
        // Eight KiB of authored text can exceed the bridge budget after JSON escaping.
        val arguments = base + authoring + ("body" to "\n".repeat(8192))
        assertTrue(McpJson.encode(arguments).toByteArray(Charsets.UTF_8).size > McpJson.INPUT_BYTES)
        try {
            McpToolCodec.parse("drafts.update", arguments)
            fail("Expected encoded argument budget rejection")
        } catch (error: McpToolInputException) {
            assertEquals("invalid_arguments", error.code)
        }
    }
}
