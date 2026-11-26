package app.smallthings.email.feature.mcp.tools

import app.smallthings.email.feature.mcp.backend.MailBodyMode
import app.smallthings.email.feature.mcp.backend.MailMutation
import app.smallthings.email.feature.mcp.protocol.McpJson
import app.smallthings.email.feature.mcp.policy.Capability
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
    fun catalogHasStrictSchemasAndNoRemoteApprovalTools() {
        assertEquals(20, McpToolCatalog.entries.size)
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
