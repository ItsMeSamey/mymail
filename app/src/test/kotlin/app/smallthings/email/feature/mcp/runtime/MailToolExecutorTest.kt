package app.smallthings.email.feature.mcp.runtime

import app.smallthings.email.feature.mcp.backend.*
import app.smallthings.email.feature.mcp.protocol.McpJson
import app.smallthings.email.feature.mcp.protocol.McpWire
import app.smallthings.email.feature.mcp.tools.MailCommand
import app.smallthings.email.feature.mcp.tools.McpToolCodec
import app.smallthings.email.feature.mcp.ui.McpUiOperationKind
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MailToolExecutorTest {
    private val key = MailKey("account", 2, 9007199254740993L)
    private val access = MailAccess(setOf("account"))
    private val arguments = mapOf<String, Any?>(
        "connection_token" to "a".repeat(64), "account_id" to key.accountId,
        "folder_id" to key.folderId.toString(), "message_id" to key.messageId.toString(),
    )

    private fun command(name: String, args: Map<String, Any?>): MailCommand =
        McpToolCodec.parse(name, McpJson.parseObject(McpJson.encode(args))) as MailCommand

    private fun read(draft: Boolean = false, extra: Map<String, Any?> = emptyMap()): MailCommand.Read =
        command(if (draft) "drafts.read" else "messages.read", arguments + extra) as MailCommand.Read

    @Test
    fun storedMessageExposesSeparateDownloadVersionAndDraftKeepsItsAuthoringVersion(): Unit = runBlocking {
        val backend = FakeBackend()
        val executor = MailToolExecutor(backend)
        backend.downloadVersion = "e".repeat(64)
        val row = executor.read(read(), access)
        assertEquals("version", row["version"])
        assertEquals(backend.downloadVersion, row["download_version"])
        backend.downloadVersion = null
        assertNull(executor.read(read(), access)["download_version"])
        assertFalse(executor.read(read(draft = true), access).containsKey("download_version"))
    }

    @Test
    fun folderReadReturnsOnlySupportedValuesAndBindsRevisionAtDisclosure(): Unit = runBlocking {
        var revision = "a".repeat(64)
        val backend = object : MailBackend by FakeBackend() {
            override suspend fun folderSettings(access: MailAccess, accountId: String, folderId: Long):
                app.smallthings.email.compat.legacy.mailstore.FolderSettingSnapshot {
                assertEquals(setOf("account"), access.accountIds)
                assertEquals("account", accountId)
                assertEquals(2L, folderId)
                return app.smallthings.email.compat.legacy.mailstore.FolderSettingSnapshot(revision,
                    mapOf(app.smallthings.email.compat.legacy.mailstore.FolderSetting.VISIBLE to true))
            }
        }
        val executor = MailToolExecutor(backend)
        val call = command("folders.get_settings", arguments - "message_id")
        val (row, fingerprint) = executor.readForDisclosure(call, access)
        assertEquals(mapOf("visible" to true), row["settings"])
        assertEquals(revision, row["version"])
        revision = "b".repeat(64)
        assertNotEquals(fingerprint, executor.readForDisclosure(call, access).second)
        val failure = runCatching { executor.read(call, MailAccess(setOf("other"))) }.exceptionOrNull()
        assertEquals("account_not_permitted", (failure as? MailBackendException)?.code)
    }

    @Test
    fun accountsAreSortedAndBytePaginationNeverSkipsRecords() = runBlocking {
        val backend = FakeBackend()
        backend.accounts = (1..7).reversed().map {
            MailAccount("account-$it", "\"".repeat(100), "a@example.invalid", emptyList())
        }
        val scoped = MailAccess(backend.accounts.map { it.id }.toSet())
        val budget = MailResultBudget(750)
        val executor = MailToolExecutor(backend, budget)
        val seen = mutableListOf<String>()
        var offset = 0
        do {
            val cmd = command("accounts.list", mapOf("connection_token" to "a".repeat(64), "offset" to offset))
            val result = executor.read(cmd, scoped)
            assertTrue(budget.fits(result))
            val page = rows(result, "accounts")
            assertTrue(page.isNotEmpty())
            seen += page.map { it["account_id"] as String }
            val next = result["next_offset"] as? Int
            if (next != null) assertTrue(next > offset)
            offset = next ?: -1
        } while (offset >= 0)
        assertEquals((1..7).map { "account-$it" }, seen)
    }

    @Test
    fun searchCursorUsesLastReturnedMessageWhenByteBudgetTrimsPage() = runBlocking {
        val backend = FakeBackend()
        backend.searchResult = MailPage((100L downTo 96L).map {
            summary(key.copy(messageId = it), "\"".repeat(250))
        }, 96)
        val result = MailToolExecutor(backend, MailResultBudget(1400)).read(
            command("messages.search", mapOf("connection_token" to "a".repeat(64), "account_id" to "account")), access,
        )
        val messages = rows(result, "messages")
        assertTrue(messages.size in 1..4)
        assertEquals(messages.last()["message_id"], result["next_before_id"])
    }

    @Test
    fun oversizedSingleRecordFailsExplicitly() = runBlocking {
        val backend = FakeBackend().apply {
            accounts = listOf(MailAccount("account", "\"".repeat(2000), "a@example.invalid", emptyList()))
        }
        val failure = try {
            MailToolExecutor(backend, MailResultBudget(500)).read(
                command("accounts.list", mapOf("connection_token" to "a".repeat(64))), access,
            )
            null
        } catch (error: MailBackendException) { error.code }
        assertEquals("result_too_large", failure)
    }

    @Test
    fun escapedUnicodeBodyPagesRoundTripWithoutSplittingOrSkippingCodepoints() = runBlocking {
        val backend = FakeBackend().apply { body = "\ud83d\ude00\"\n".repeat(150) }
        val executor = MailToolExecutor(backend, MailResultBudget(700))
        val assembled = StringBuilder()
        var offset = 0
        do {
            val result = executor.read(read(extra = mapOf("body_offset" to offset)), access)
            val text = result["body"] as String
            assertFalse(text.isEmpty())
            assembled.append(text)
            val next = result["next_body_offset"] as? Int
            if (next != null) {
                assertEquals(offset + text.codePointCount(0, text.length), next)
                assertTrue(next > offset)
            }
            offset = next ?: -1
        } while (offset >= 0)
        assertEquals(backend.body, assembled.toString())
    }

    @Test
    fun attachmentCursorExposesEveryMetadataRecord() = runBlocking {
        val backend = FakeBackend().apply {
            body = "body"
            attachments = (0..7).map { MailAttachment("name-$it" + "\"".repeat(70), "text/plain", it.toLong()) }
        }
        val executor = MailToolExecutor(backend, MailResultBudget(1000))
        val seen = mutableListOf<Int>()
        var offset = 0
        do {
            val result = executor.read(read(extra = mapOf("attachment_offset" to offset)), access)
            assertEquals(8, result["attachment_count"])
            seen += rows(result, "attachments").map { it["index"] as Int }
            val next = result["next_attachment_offset"] as? Int
            if (next != null) assertTrue(next > offset)
            offset = next ?: -1
        } while (offset >= 0)
        assertEquals((0..7).toList(), seen)
    }

    @Test
    fun attachmentBytePageFitsWireAndApprovalBindsBytesAndWholeAttachment() = runBlocking {
        val version = "d".repeat(64)
        val hash = "e".repeat(64)
        val bytes = ByteArray(MailAttachmentLimits.MAX_CHUNK_BYTES) { it.toByte() }
        val scope = mutableListOf<Set<String>>()
        val backend = object : MailBackend by FakeBackend() {
            override suspend fun readAttachment(
                access: MailAccess, key: MailKey, version: String, index: Int, offset: Int, limit: Int,
            ): MailAttachmentPage {
                scope += access.accountIds
                val attachment = MailAttachment("Synthetic 📎.bin", "application/octet-stream",
                    bytes.size.toLong() + 1, hash)
                return MailAttachmentPage(key, version, index, attachment, offset, bytes.size, bytes,
                    "Subject", "f".repeat(64).takeIf { access.bindReadSnapshot })
            }
        }
        val executor = MailToolExecutor(backend)
        val call = command("attachments.read", arguments + mapOf("expected_version" to version, "attachment_index" to 0))
        val (page, fingerprint) = executor.readForDisclosure(call, access)
        assertTrue(MailResultBudget().fits(page))
        assertArrayEquals(bytes, Base64.getDecoder().decode(page["data_base64"] as String))
        assertEquals(bytes.size, page["next_byte_offset"])
        assertEquals(hash, (page["attachment"] as Map<*, *>)["sha256"])
        bytes[0] = 8
        assertNotEquals(fingerprint, executor.readForDisclosure(call, access).second)
        try {
            executor.read(call, MailAccess(setOf("other")))
            fail("Expected account scope rejection")
        } catch (failure: MailBackendException) {
            assertEquals("account_not_permitted", failure.code)
        }
        assertEquals(listOf(setOf(key.accountId), setOf(key.accountId)), scope)
    }

    @Test
    fun anOversizedAttachmentIsNotSilentlyOmitted() = runBlocking {
        val backend = FakeBackend().apply {
            attachments = listOf(MailAttachment("\"".repeat(4000), "text/plain", null))
        }
        val failure = try {
            MailToolExecutor(backend, MailResultBudget(700)).read(read(), access)
            null
        } catch (error: MailBackendException) { error.code }
        assertEquals("result_too_large", failure)
    }

    @Test
    fun authoredDraftReadUsesDedicatedBackendAndKeepsFormatMeaning() = runBlocking {
        val backend = FakeBackend().apply { body = "authored <text>"; format = MailBodyFormat.HTML }
        val result = MailToolExecutor(backend).read(read(draft = true), access)
        assertEquals(0, backend.messageReads)
        assertEquals(1, backend.draftReads)
        assertEquals("authored <text>", result["body"])
        assertEquals("plain", result["body_format"])
        assertEquals("html", result["format"])
        assertEquals("version", result["version"])
    }

    @Test
    fun resultBudgetIncludesWorstEscapedResponseAndStatusWrapper() {
        val budget = MailResultBudget()
        val payload = mapOf<String, Any?>("body" to "\"\n".repeat(2000))
        assertTrue(budget.fits(payload))
        val wire = McpWire.response("\u0000".repeat(128), McpWire.toolResult("Email operation completed.", mapOf(
            "operation_id" to "o".repeat(128), "request_id" to "r".repeat(128),
            "status" to "succeeded", "result" to payload,
        )))
        assertTrue(wire.toByteArray(Charsets.UTF_8).size <= McpJson.RESPONSE_BYTES)
    }

    @Test
    fun originalIdentityIndexesAndAbsentDisplayNamesSurviveMapping() {
        val account = MailAccount("account", "Account", "a@example.invalid",
            listOf(MailIdentity(7, MailAddress("alternate@example.invalid"))))
        val identity = rows(MailResultJson.account(account), "identities").single()
        assertEquals(7, identity["identity_index"])
        assertFalse(identity.containsKey("name"))
        val unknown = MailResultJson.attachment(MailAttachment(null, "text/plain", null), 0)
        assertNull(unknown["size_bytes"])
    }

    @Test
    fun queuedReceiptDoesNotClaimDeliveryOrLoseLongPrecision() {
        val result = MailToolExecutor(FakeBackend()).mutationReceipt(
            MailMutationReceipt("queued", key, "version", Long.MAX_VALUE),
        )
        assertEquals("queued", result["status"])
        assertEquals(Long.MAX_VALUE.toString(), result["outbox_message_id"])
    }

    @Test
    fun readPreviewDoesNotReadMailAndFingerprintIncludesEffectiveScope() = runBlocking {
        val backend = FakeBackend()
        val executor = MailToolExecutor(backend)
        val cmd = command("accounts.list", mapOf("connection_token" to "a".repeat(64)))
        val first = executor.localPreview(cmd, null, setOf("account", "other"))
        val reordered = executor.localPreview(cmd, null, setOf("other", "account"))
        val narrower = executor.localPreview(cmd, null, setOf("account"))
        assertEquals(first.fingerprint, reordered.fingerprint)
        assertNotEquals(first.fingerprint, narrower.fingerprint)
        assertTrue(first.targetDescriptions.contains("Other account (other@example.invalid)"))
        assertEquals(McpUiOperationKind.READ, first.kind)
        assertNull(first.body)
        assertEquals(0, backend.messageReads)
        assertEquals(0, backend.draftReads)
        assertEquals(0, backend.searchReads)
        assertEquals(0, backend.folderReads)
    }

    @Test
    fun sendPreviewUsesPreparedFinalMimeFieldsIncludingBccAndAttachmentDigest() = runBlocking {
        val cmd = command("drafts.send", arguments + mapOf(
            "operation_id" to "send-1", "expected_version" to "version",
        )) as MailCommand.Mutate
        val summary = MailOperationSummary(
            "send", "account", "Final subject", source = key,
            from = MailAddress("from@example.invalid"), to = listOf(MailAddress("to@example.invalid")),
            cc = listOf(MailAddress("cc@example.invalid")), bcc = listOf(MailAddress("always-bcc@example.invalid")),
            body = "Final body\nSignature\nIncluded quote",
            attachments = listOf(MailAttachment("file.txt", "text/plain", 5, "attachment-digest")),
        )
        val prepared = PreparedMailOperation(cmd.mutation, "final-fingerprint", summary,
            "version", "source-digest", "account-version", byteArrayOf())
        val preview = MailToolExecutor(FakeBackend()).localPreview(cmd, prepared, setOf("account"))
        assertEquals("final-fingerprint", preview.fingerprint)
        assertEquals(summary.body, preview.body)
        assertEquals(listOf("from@example.invalid"), preview.from)
        assertEquals(listOf("always-bcc@example.invalid"), preview.bcc)
        assertEquals(listOf("cc@example.invalid"), preview.cc)
        assertEquals("attachment-digest", preview.attachments.single().digest)
        assertEquals(McpUiOperationKind.SEND, preview.kind)
    }

    @Test
    fun mismatchedPreparedMutationCannotSupplyAnotherOperationPreview() = runBlocking {
        val first = command("drafts.send", arguments + mapOf("operation_id" to "first", "expected_version" to "version")) as MailCommand.Mutate
        val second = command("drafts.send", arguments + mapOf(
            "operation_id" to "second", "expected_version" to "version",
            "message_id" to (key.messageId + 1).toString(),
        )) as MailCommand.Mutate
        val prepared = PreparedMailOperation(first.mutation, "fingerprint",
            MailOperationSummary("send", "account", "Subject",
                from = MailAddress("sender@example.invalid"), to = listOf(MailAddress("recipient@example.invalid")),
                body = "Final body"), null, null, "account-version", null)
        try {
            MailToolExecutor(FakeBackend()).localPreview(second, prepared, setOf("account"))
            fail("Expected unrelated snapshot rejection")
        } catch (error: MailBackendException) {
            assertEquals("invalid_prepared_operation", error.code)
        }
    }


    @Test
    fun simultaneousBodyAndAttachmentPaginationMakesIndependentProgress() = runBlocking {
        val backend = FakeBackend().apply {
            body = "\n".repeat(500)
            attachments = (0..7).map { MailAttachment("file-$it" + "\"".repeat(70), "text/plain", 1) }
        }
        val executor = MailToolExecutor(backend, MailResultBudget(1000))
        val text = StringBuilder()
        val attachmentIndexes = mutableListOf<Int>()
        var bodyOffset = 0
        var attachmentOffset = 0
        var sawTwoContinuations = false
        do {
            val result = executor.read(read(extra = mapOf(
                "body_offset" to bodyOffset, "attachment_offset" to attachmentOffset,
            )), access)
            val fragment = result["body"] as String
            text.append(fragment)
            attachmentIndexes += rows(result, "attachments").map { it["index"] as Int }
            val nextBody = result["next_body_offset"] as? Int
            val nextAttachment = result["next_attachment_offset"] as? Int
            if (nextBody != null) assertTrue(nextBody > bodyOffset)
            if (nextAttachment != null) assertTrue(nextAttachment > attachmentOffset)
            if (nextBody != null && nextAttachment != null) sawTwoContinuations = true
            bodyOffset = nextBody ?: backend.body.codePointCount(0, backend.body.length)
            attachmentOffset = nextAttachment ?: backend.attachments.size
        } while (bodyOffset < backend.body.codePointCount(0, backend.body.length) || attachmentOffset < backend.attachments.size)
        assertTrue(sawTwoContinuations)
        assertEquals(backend.body, text.toString())
        assertEquals((0..7).toList(), attachmentIndexes)
    }

    @Test
    fun outOfScopeBackendAccountResultIsRejectedInsteadOfDisclosed() = runBlocking {
        val backend = FakeBackend().apply { enforceScope = false }
        val failure = try {
            MailToolExecutor(backend).read(command("accounts.list", mapOf("connection_token" to "a".repeat(64))), access)
            null
        } catch (error: MailBackendException) { error.code }
        assertEquals("invalid_backend_result", failure)
    }

    @Test
    fun askReadRejectsBackendContentWithoutSnapshotBinding() = runBlocking {
        for (draft in listOf(false, true)) {
            val backend = FakeBackend().apply { readRevision = null }
            val failure = runCatching {
                MailToolExecutor(backend).readForDisclosure(read(draft = draft), access)
            }.exceptionOrNull()
            assertTrue(failure is MailBackendException)
            assertEquals("invalid_prepared_operation", (failure as MailBackendException).code)
            assertEquals(0, backend.targetReads)
        }
    }

    @Test
    fun readApprovalUsesHumanTargetMetadataWithoutReturningMessageBody() = runBlocking {
        val backend = FakeBackend()
        val preview = MailToolExecutor(backend).localPreview(read(), null, access.accountIds)
        assertEquals("Subject", preview.subject)
        assertNull(preview.body)
        assertTrue(preview.targetDescriptions.contains("Read message in Inbox"))
        assertFalse(preview.targetDescriptions.any { key.messageId.toString() in it })
        assertEquals(1, backend.messageReads)
        assertEquals(0, backend.draftReads)
        assertEquals(1, backend.targetReads)
    }

    @Test
    fun moveApprovalFormatsSourceAndDestinationAsOneLocalLabel() = runBlocking {
        val cmd = command("messages.move", arguments + mapOf(
            "operation_id" to "move-1", "destination_folder_id" to "3",
        )) as MailCommand.Mutate
        val prepared = PreparedMailOperation(cmd.mutation, "fingerprint",
            MailOperationSummary("move", "account", "Subject", source = key, destinationFolderId = 3),
            "version", null, "account-version", null)
        val preview = MailToolExecutor(FakeBackend()).localPreview(cmd, prepared, access.accountIds) { source, destination ->
            assertEquals("Inbox", source)
            assertEquals("Archive", destination)
            "From $source to $destination"
        }
        assertEquals(listOf("From Inbox to Archive"), preview.targetDescriptions)
        assertEquals("fingerprint", preview.fingerprint)
    }

    @Test
    fun flagApprovalUsesConciseHumanActionAndFolderName() = runBlocking {
        val cmd = command("messages.set_flag", arguments + mapOf(
            "operation_id" to "unstar-1", "flag" to "starred", "value" to false,
        )) as MailCommand.Mutate
        val prepared = PreparedMailOperation(cmd.mutation, "fingerprint",
            MailOperationSummary("set_flag", "account", "Subject", source = key),
            "version", null, "account-version", null)
        val preview = MailToolExecutor(FakeBackend()).localPreview(cmd, prepared, access.accountIds)
        assertTrue(preview.targetDescriptions.contains("Remove star"))
        assertTrue(preview.targetDescriptions.contains("Inbox"))
        assertFalse(preview.targetDescriptions.any { "false" in it })
    }


    @Test
    fun completeBodyCanFitWhenItsTruncatedNumericCursorDoesNot() {
        fun payload(text: String, next: Int?): Map<String, Any?> =
            mapOf("padding" to "p".repeat(300), "body" to text, "next_body_offset" to next,
                "attachments" to emptyList<Any>(), "next_attachment_offset" to null)
        val complete = payload("ab", null)
        val bytes = McpJson.encode(complete).toByteArray(Charsets.UTF_8).size
        val budget = MailResultBudget(bytes)
        assertTrue(budget.fits(complete))
        assertFalse(budget.fits(payload("a", 1_000_000_001)))
        val result = MailReadPager(budget).body(
            "ab", 1_000_000_000, null, emptyList(), 0, 25, mapOf("padding" to "p".repeat(300)),
        )
        assertEquals("ab", result["body"])
        assertNull(result["next_body_offset"])
    }

    @Test
    fun truncatedBodyMatchesExactMoshiBytesAtEveryScalarSeam() {
        val fixed = mapOf("padding" to "p".repeat(300))
        val attachment = MailAttachment("quoted \"file\"", "text/plain", null)
        val rows = listOf(MailResultJson.attachment(attachment, 0))
        // Include all short and six-byte control escapes, ordinary slash, BMP widths
        // and supplementary code points. A trailing run forces a proper prefix.
        val prefix = (0..31).joinToString("") { it.toChar().toString() } + "\"\\/\u007f¢€\u2028\u2029😀"
        val text = prefix + "tail".repeat(5)
        for (offset in listOf(8, Int.MAX_VALUE - text.codePointCount(0, text.length))) {
            for (count in 1..prefix.codePointCount(0, prefix.length)) {
                val expected = fixed + mapOf(
                    "body" to text.substring(0, text.offsetByCodePoints(0, count)),
                    "next_body_offset" to offset + count, "attachments" to rows, "next_attachment_offset" to 1,
                )
                val bytes = McpJson.encode(expected).toByteArray(Charsets.UTF_8).size
                val budget = MailResultBudget(bytes)
                val end = offset + text.codePointCount(0, text.length)
                val page = MailReadPager(budget).body(text, offset, end, listOf(attachment, attachment), 0, 1, fixed)
                assertEquals(McpJson.encode(expected), McpJson.encode(page))
                assertTrue(budget.fits(page))
                val tight = MailReadPager(MailResultBudget(bytes - 1))
                val smaller = runCatching { tight.body(text, offset, end, listOf(attachment, attachment), 0, 1, fixed) }
                if (count == 1) {
                    assertEquals("result_too_large", (smaller.exceptionOrNull() as? MailBackendException)?.code)
                } else {
                    assertEquals(offset + count - 1, smaller.getOrThrow()["next_body_offset"])
                }
            }
        }
    }

    @Test
    fun truncatedBodyRequiresProgressAndRejectsMalformedTailBeforeBudgeting() {
        val fixed = mapOf("padding" to "p".repeat(300))
        val pager = MailReadPager(MailResultBudget(256))
        fun failure(text: String, offset: Int = 0, next: Int? = null): String? {
            val error = runCatching { pager.body(text, offset, next, emptyList(), 0, 25, fixed) }.exceptionOrNull()
            return (error as? MailBackendException)?.code
        }
        assertEquals("invalid_mail_content", failure("abc\uD800"))
        assertEquals("invalid_mail_content", failure("abc\uDC00"))
        assertEquals("invalid_backend_page", failure("ab", Int.MAX_VALUE - 1))
        assertEquals("invalid_backend_page", failure("ab", next = 3))
        assertEquals("result_too_large", failure(""))
        assertEquals("result_too_large", failure("😀"))
        assertEquals("result_too_large", failure("abc"))
    }

    @Suppress("UNCHECKED_CAST")
    private fun rows(value: Map<String, Any?>, name: String): List<Map<String, Any?>> =
        value[name] as List<Map<String, Any?>>

    private fun summary(value: MailKey, subject: String = "Subject") = MailSummary(
        value, value.messageId, subject, listOf(MailAddress("from@example.invalid")),
        emptyList(), 1, false, false, false,
    )

    private inner class FakeBackend : MailBackend {
        var accounts = listOf(
            MailAccount("account", "Main account", "a@example.invalid", emptyList()),
            MailAccount("other", "Other account", "other@example.invalid", emptyList()),
        )
        var downloadVersion: String? = null
        var body = ""
        var readRevision: String? = "a".repeat(64)
        var format = MailBodyFormat.PLAIN
        var attachments = emptyList<MailAttachment>()
        var searchResult = MailPage(emptyList(), null)
        var totalCalls = 0
        var enforceScope = true
        var targetReads = 0
        var messageReads = 0
        var draftReads = 0
        var searchReads = 0
        var folderReads = 0
        override suspend fun listAccounts(access: MailAccess): List<MailAccount> {
            totalCalls++; return if (enforceScope) accounts.filter { it.id in access.accountIds } else accounts
        }
        override suspend fun listFolders(access: MailAccess, accountId: String): List<MailFolder> {
            totalCalls++; folderReads++
            return listOf(MailFolder(2, "Inbox", "REGULAR", 0), MailFolder(3, "Archive", "ARCHIVE", 0))
        }
        override suspend fun describeTarget(access: MailAccess, key: MailKey): MailTarget {
            targetReads++; return MailTarget("Main account", "Inbox", "Target subject")
        }
        override suspend fun search(access: MailAccess, accountId: String, query: MailQuery): MailPage {
            totalCalls++; searchReads++; return searchResult
        }
        private fun page(offset: Int, limit: Int): Pair<String, Int?> {
            val count = body.codePointCount(0, body.length)
            val end = minOf(count, offset + limit)
            return body.substring(body.offsetByCodePoints(0, offset), body.offsetByCodePoints(0, end)) to end.takeIf { it < count }
        }
        override suspend fun read(access: MailAccess, key: MailKey, offset: Int, limit: Int): MailContent {
            totalCalls++; messageReads++
            val (text, next) = page(offset, limit)
            return MailContent(summary(key), emptyList(), emptyList(), text, format, offset, next, true, "version", attachments, readRevision, downloadVersion)
        }
        override suspend fun readDraft(access: MailAccess, key: MailKey, offset: Int, limit: Int): MailDraftContent {
            totalCalls++; draftReads++
            val (text, next) = page(offset, limit)
            return MailDraftContent(key, "version", 0, "Subject", emptyList(), emptyList(), emptyList(),
                text, format, offset, next, attachments, readRevision)
        }
        override suspend fun prepare(access: MailAccess, mutation: MailMutation): PreparedMailOperation = error("unused")
        override suspend fun execute(access: MailAccess, prepared: PreparedMailOperation, commitGate: MailCommitGate): MailMutationReceipt =
            error("Mutation dispatch is outside executor")
    }
}
