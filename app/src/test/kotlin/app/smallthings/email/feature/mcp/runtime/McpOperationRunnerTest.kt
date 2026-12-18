package app.smallthings.email.feature.mcp.runtime

import app.smallthings.email.feature.mcp.api.McpAppNavigation
import app.smallthings.email.feature.mcp.api.McpAppNavigationException
import app.smallthings.email.feature.mcp.api.McpPreparedNavigation
import app.smallthings.email.feature.mcp.api.McpReaderFormat
import app.smallthings.email.feature.mcp.api.McpAppSettings
import app.smallthings.email.feature.mcp.api.McpSettingDefinition
import app.smallthings.email.feature.mcp.backend.*
import app.smallthings.email.feature.mcp.policy.*
import app.smallthings.email.feature.mcp.protocol.McpJson
import app.smallthings.email.feature.mcp.tools.*
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import org.junit.Assert.*
import org.junit.Test

/** Synthetic mail only. The real policy engine, canonical tool decoder and result adapter are used. */
class McpOperationRunnerTest {
    @Test fun `remote search status waits for terminal receipt and repeated operation cannot rerun query`() = runBlocking {
        val f = Fixture()
        val command = f.command("messages.search_remote")
        val operation = f.submit(command)
        f.backend.afterGate = {
            assertEquals(OperationState.STARTED, f.record(operation).state)
            assertNull(f.engine.operationStatus(f.caller, f.connection.token, operation.id).resultJson)
        }
        f.runner.run(operation.id)
        val status = f.engine.operationStatus(f.caller, f.connection.token, operation.id)
        assertEquals(OperationState.SUCCEEDED, status.state)
        assertEquals("search_failed", McpJson.parseObject(status.resultJson!!)["status"])
        assertEquals(operation.id, f.submit(command).id)
        f.runner.run(operation.id)
        assertEquals(1, f.backend.writes)
    }

    @Test fun `revoked broker after prepare cannot cross final commit gate`() = runBlocking {
        val f = Fixture()
        val operation = f.submit()
        f.backend.beforeGate = { f.brokerAllowed = false }
        f.runner.run(operation.id)
        assertEquals(0, f.backend.writes)
        assertEquals(OperationState.FAILED, f.record(operation).state)
        assertFalse(f.record(operation).commitAttempted)
        assertNull(f.record(operation).resultJson)
    }

    @Test fun `account scope change after prepare cancels dispatch without writes`() = runBlocking {
        val f = Fixture()
        val operation = f.submit()
        f.backend.beforeGate = {
            f.engine.updateConnectionLocally(f.connection.connectionId, 0, "Agent", f.policy(setOf("other")))
        }
        f.runner.run(operation.id)
        assertEquals(0, f.backend.writes)
        assertEquals(OperationState.CANCELLED, f.record(operation).state)
        assertNull(f.record(operation).resultJson)
    }

    @Test fun `changed final draft fingerprint cannot reuse approval`() = runBlocking {
        val f = Fixture(sendMode = PermissionMode.ASK)
        val operation = f.submit()
        f.engine.approveOperationLocally(operation.id, FINGERPRINT)
        f.backend.fingerprint = OTHER_FINGERPRINT
        f.runner.run(operation.id)
        assertEquals(0, f.backend.writes)
        assertEquals(OperationState.FAILED, f.record(operation).state)
        assertEquals("conflict", f.record(operation).errorCode)
    }

    @Test fun `cancelled preparation becomes failed rather than abandoned started`() = runBlocking {
        val f = Fixture()
        val operation = f.submit()
        f.backend.beforePrepare = { throw CancellationException("synthetic") }
        val failure = runCatching { f.runner.run(operation.id) }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(0, f.backend.writes)
        assertEquals(OperationState.FAILED, f.record(operation).state)
        assertEquals("cancelled", f.record(operation).errorCode)
    }

    @Test fun `cancel after commit admission remains unknown and cannot replay`() = runBlocking {
        val f = Fixture()
        val operation = f.submit()
        f.backend.afterGate = { throw CancellationException("synthetic outer commit interruption") }
        assertTrue(runCatching { f.runner.run(operation.id) }.exceptionOrNull() is CancellationException)
        assertEquals(1, f.backend.writes)
        assertEquals(OperationState.UNKNOWN, f.record(operation).state)
        f.runner.run(operation.id)
        assertEquals(1, f.backend.writes)
        assertNull(f.record(operation).resultJson)
    }

    @Test fun `outer transaction failure never produces queued success`() = runBlocking {
        val f = Fixture()
        val operation = f.submit()
        f.backend.afterGate = {
            assertEquals(OperationState.STARTED, f.record(operation).state)
            assertNull(f.record(operation).resultJson)
            throw IOException("synthetic commit failure")
        }
        f.runner.run(operation.id)
        assertEquals(OperationState.UNKNOWN, f.record(operation).state)
        assertNull(f.record(operation).resultJson)
    }

    @Test fun `success records durable queue receipt only after backend returns`() = runBlocking {
        val f = Fixture()
        val operation = f.submit()
        f.backend.afterGate = {
            assertEquals(OperationState.STARTED, f.record(operation).state)
            assertTrue(f.record(operation).commitAttempted)
            assertNull(f.record(operation).resultJson)
        }
        f.runner.run(operation.id)
        assertEquals(OperationState.SUCCEEDED, f.record(operation).state)
        val result = McpJson.parseObject(f.record(operation).resultJson!!)
        assertEquals("queued", result["status"])
        assertEquals("72", result["outbox_message_id"])
        assertFalse(result.containsKey("sent"))
        assertEquals(setOf(ACCOUNT), f.backend.lastScope)
        f.runner.run(operation.id)
        assertEquals(1, f.backend.writes)
    }

    @Test fun `read ask applies to account and folder lists before backend access`() = runBlocking {
        for (name in listOf("accounts.list", "folders.list")) {
            val f = Fixture(readMode = PermissionMode.ASK)
            val command = f.command(name)
            val operation = f.submit(command)
            f.runner.run(operation.id)
            assertEquals(OperationState.PENDING, f.record(operation).state)
            assertEquals(0, f.backend.reads)
            f.engine.approveOperationLocally(operation.id, f.record(operation).fingerprint)
            f.runner.run(operation.id)
            assertEquals(1, f.backend.reads)
            assertEquals(OperationState.SUCCEEDED, f.record(operation).state)
            assertNotNull(f.record(operation).resultJson)
            assertEquals(0, f.backend.writes)
        }
    }

    @Test fun `read loaded after approval is discarded when broker revokes before disclosure gate`() = runBlocking {
        val f = Fixture(readMode = PermissionMode.ASK)
        val operation = f.submit(f.command("accounts.list"))
        f.engine.approveOperationLocally(operation.id, f.record(operation).fingerprint)
        f.backend.afterRead = { f.brokerAllowed = false }
        f.runner.run(operation.id)
        assertEquals(1, f.backend.reads)
        assertEquals(OperationState.FAILED, f.record(operation).state)
        assertNull(f.record(operation).resultJson)
        assertEquals(0, f.backend.writes)
    }

    @Test fun `completed approved read is redacted after connection policy revision`() = runBlocking {
        val f = Fixture(readMode = PermissionMode.ASK)
        val operation = f.submit(f.command("folders.list"))
        f.engine.approveOperationLocally(operation.id, f.record(operation).fingerprint)
        f.runner.run(operation.id)
        assertNotNull(f.engine.operationStatus(f.caller, f.connection.token, operation.id).resultJson)
        f.engine.updateConnectionLocally(f.connection.connectionId, 0, "Agent", f.policy())
        val status = f.engine.operationStatus(f.caller, f.connection.token, operation.id)
        assertNull(status.resultJson)
        assertEquals("policy_changed", status.errorCode)
    }

    @Test fun `restored command cannot gain capability from mismatched journal metadata`() = runBlocking {
        val f = Fixture()
        val operation = f.submit()
        f.repository.changeOperation(operation.id) { it.copy(capability = Capability.READ) }
        f.runner.run(operation.id)
        assertEquals(OperationState.FAILED, f.record(operation).state)
        assertFalse(f.record(operation).commitAttempted)
        assertEquals(0, f.backend.preparations)
        assertEquals(0, f.backend.reads)
        assertEquals(0, f.backend.writes)
        assertNull(f.record(operation).resultJson)
    }

    @Test fun `restored command cannot substitute another account`() = runBlocking {
        val f = Fixture(authorizedAccounts = setOf(ACCOUNT, "other"))
        val operation = f.submit()
        f.repository.changeOperation(operation.id) { it.copy(requestedAccountIds = setOf("other")) }
        f.runner.run(operation.id)
        assertEquals(OperationState.FAILED, f.record(operation).state)
        assertFalse(f.record(operation).commitAttempted)
        assertEquals(0, f.backend.preparations)
        assertEquals(0, f.backend.writes)
        assertNull(f.record(operation).resultJson)
    }


    @Test fun `actual worker cancellation before commit persists failed cleanup`() = runBlocking {
        withTimeout(5_000) {
            val f = Fixture()
            val operation = f.submit()
            val reached = CompletableDeferred<Unit>()
            f.backend.beforePrepare = { reached.complete(Unit); awaitCancellation() }
            val worker = launch { f.runner.run(operation.id) }
            reached.await()
            worker.cancelAndJoin()
            assertTrue(worker.isCancelled)
            assertEquals(OperationState.FAILED, f.record(operation).state)
            assertEquals("cancelled", f.record(operation).errorCode)
            assertFalse(f.record(operation).commitAttempted)
            assertEquals(0, f.backend.writes)
        }
    }

    @Test fun `actual worker cancellation after commit persists unknown cleanup`() = runBlocking {
        withTimeout(5_000) {
            val f = Fixture()
            val operation = f.submit()
            val reached = CompletableDeferred<Unit>()
            f.backend.afterGate = { reached.complete(Unit); awaitCancellation() }
            val worker = launch { f.runner.run(operation.id) }
            reached.await()
            worker.cancelAndJoin()
            assertTrue(worker.isCancelled)
            assertEquals(OperationState.UNKNOWN, f.record(operation).state)
            assertEquals(1, f.backend.writes)
            assertNull(f.record(operation).resultJson)
            f.runner.run(operation.id)
            assertEquals(1, f.backend.writes)
        }
    }

    @Test fun `approved targeted read publishes unchanged snapshot only`() = runBlocking {
        for (name in listOf("messages.read", "drafts.read")) {
            val f = Fixture(readMode = PermissionMode.ASK)
            val operation = f.submit(f.command(name))
            f.engine.approveOperationLocally(operation.id, f.record(operation).fingerprint)
            f.runner.run(operation.id)
            assertEquals(OperationState.SUCCEEDED, f.record(operation).state)
            assertEquals("Synthetic revision A", McpJson.parseObject(f.record(operation).resultJson!!)["body"])
            assertEquals(0, f.backend.targetDescriptions)
            assertEquals(2, f.backend.reads)
            assertEquals(0, f.backend.writes)
        }
    }

    @Test fun `changed targeted snapshot cannot reuse read approval or publish result`() = runBlocking {
        for (name in listOf("messages.read", "drafts.read")) {
            val f = Fixture(readMode = PermissionMode.ASK)
            val operation = f.submit(f.command(name))
            f.engine.approveOperationLocally(operation.id, f.record(operation).fingerprint)
            f.backend.readRevision = OTHER_FINGERPRINT
            f.backend.readBody = "Synthetic revision B"
            // A later current revision matching A must not bless the already-read B payload.
            f.backend.afterRead = { f.backend.readRevision = FINGERPRINT }
            f.runner.run(operation.id)
            assertEquals(OperationState.FAILED, f.record(operation).state)
            assertEquals("conflict", f.record(operation).errorCode)
            assertFalse(f.record(operation).commitAttempted)
            assertNull(f.record(operation).resultJson)
            assertNull(f.engine.operationStatus(f.caller, f.connection.token, operation.id).resultJson)
            assertEquals(0, f.backend.targetDescriptions)
            assertEquals(2, f.backend.reads)
            assertEquals(0, f.backend.writes)
        }
    }

    @Test fun `later edit cannot replace the approved snapshot already returned by backend`() = runBlocking {
        val f = Fixture(readMode = PermissionMode.ASK)
        val operation = f.submit(f.command("drafts.read"))
        f.engine.approveOperationLocally(operation.id, f.record(operation).fingerprint)
        f.backend.afterRead = {
            f.backend.readRevision = OTHER_FINGERPRINT
            f.backend.readBody = "Synthetic revision B"
        }
        f.runner.run(operation.id)
        assertEquals(OperationState.SUCCEEDED, f.record(operation).state)
        assertEquals("Synthetic revision A", McpJson.parseObject(f.record(operation).resultJson!!)["body"])
        assertEquals(0, f.backend.targetDescriptions)
        assertEquals(0, f.backend.writes)
    }

    @Test fun `changed returned body with same backend revision cannot reuse approval`() = runBlocking {
        for (name in listOf("messages.read", "drafts.read")) {
            val f = Fixture(readMode = PermissionMode.ASK)
            val operation = f.submit(f.command(name))
            f.engine.approveOperationLocally(operation.id, f.record(operation).fingerprint)
            // The backend revision intentionally stays A: the exact returned result must also be bound.
            f.backend.readBody = "Synthetic revision B"
            f.runner.run(operation.id)
            assertEquals(OperationState.FAILED, f.record(operation).state)
            assertEquals("conflict", f.record(operation).errorCode)
            assertFalse(f.record(operation).commitAttempted)
            assertNull(f.record(operation).resultJson)
            assertNull(f.engine.operationStatus(f.caller, f.connection.token, operation.id).resultJson)
            assertEquals(0, f.backend.targetDescriptions)
            assertEquals(2, f.backend.reads)
            assertEquals(0, f.backend.writes)
        }
    }

    @Test fun `expired preview cleanup rechecks full approval inside the settings owner`() = runBlocking {
        val f = Fixture()
        var fullApproval = true
        val engine = McpPolicyEngine(
            f.repository, isPrincipalCurrent = { it == f.caller }, clock = { 1_000_000L },
            connectedAccountIds = { setOf(ACCOUNT) }, hasFullBrokerApproval = { fullApproval },
        )
        engine.refreshConnectedAccounts()
        val key = "expiredPreviewCacheTargetMiB"
        var writes = 0
        val settings = object : McpAppSettings {
            override fun keys(accountId: String?) = listOf(key)
            override fun describe(accountId: String?, key: String): McpSettingDefinition = error("unused")
            override fun read(accountId: String?, key: String) = "0"
            override fun write(accountId: String?, key: String, value: String, commit: (() -> String) -> String): String {
                fullApproval = false
                return commit { writes++; value }
            }
        }
        val tools = McpApplicationTools(settings, org.mockito.kotlin.mock())
        val runner = McpOperationRunner(engine, f.backend, f.executor, Semaphore(1), tools)
        val command = McpToolCodec.parse("settings.set", mapOf("key" to key, "value" to "64",
            "connection_token" to f.connection.token, "operation_id" to "preview-cleanup")) as MailCommand.Application
        val grant = engine.authorizePrepare(f.caller, f.connection.token, command.capability, command.accountIds)
        engine.requireGlobalStorageTargetAccess(grant)
        val op = engine.submit(grant, "preview-cleanup", OperationSpec(command.canonicalCommand, tools.fingerprint(command, null), "app"))
        runner.run(op.id)
        runner.run(op.id)
        assertEquals(0, writes)
        val record = engine.operationForLocalUi(op.id)
        assertEquals(OperationState.FAILED, record.state)
        assertFalse(record.commitAttempted)
    }

    @Test fun `application commands recheck authority at owner dispatch and cannot repeat a completed write`() = runBlocking {
        for (name in listOf("navigation.open", "settings.set", "messages.set_reader_format")) {
            val scenarios = when (name) {
                "settings.set" -> listOf("ok", "revoked")
                "messages.set_reader_format" -> listOf("ok", "unchanged", "revoked", "rejected", "changed")
                else -> listOf("ok", "revoked", "rejected", "changed")
            }
            for (scenario in scenarios) {
                val f = Fixture()
                var calls = 0
                var revision = "first"
                val owner = object : McpAppNavigation, McpAppSettings {
                    private fun deliver(commit: (() -> String) -> String): String {
                        if (scenario == "revoked") f.brokerAllowed = false
                        return commit {
                            if (scenario == "rejected") {
                                val code = if (name == "messages.set_reader_format") "reader_target_changed" else "navigation_unavailable"
                                throw McpAppNavigationException(code)
                            }
                            if (scenario == "unchanged") return@commit "unchanged"
                            calls++
                            if (name == "messages.set_reader_format") "format_requested" else "accepted"
                        }
                    }
                    override suspend fun prepare(
                        screen: String, accountId: String?, folderId: Long?, messageId: Long?,
                    ): McpPreparedNavigation {
                        val target = revision
                        return object : McpPreparedNavigation {
                            override val revision = target
                            override suspend fun launch(commit: (() -> String) -> String) = deliver(commit)
                        }
                    }
                    override suspend fun prepareReaderFormat(
                        accountId: String, folderId: Long, messageId: Long, format: McpReaderFormat,
                    ): McpPreparedNavigation {
                        assertEquals(ACCOUNT, accountId)
                        assertEquals(9L, folderId)
                        assertEquals(21L, messageId)
                        assertEquals(McpReaderFormat.PLAIN, format)
                        val target = revision
                        return object : McpPreparedNavigation {
                            override val revision = target
                            override suspend fun launch(commit: (() -> String) -> String) = deliver(commit)
                        }
                    }
                    override fun describe(accountId: String?, key: String): McpSettingDefinition = error("unused")
                    override fun keys(accountId: String?) = listOf("theme")
                    override fun read(accountId: String?, key: String) = "dark"
                    override fun write(accountId: String?, key: String, value: String, commit: (() -> String) -> String) =
                        deliver(commit)
                }
                val tools = McpApplicationTools(owner, owner)
                val runner = McpOperationRunner(f.engine, f.backend, f.executor, Semaphore(1), tools)
                val args = when (name) {
                    "settings.set" -> mapOf("key" to "theme", "value" to "dark")
                    "messages.set_reader_format" -> mapOf("account_id" to ACCOUNT, "folder_id" to "9",
                        "message_id" to "21", "format" to "plain")
                    else -> mapOf("screen" to "home")
                }
                val command = McpToolCodec.parse(name, args + mapOf(
                    "connection_token" to f.connection.token, "operation_id" to "app-request",
                )) as MailCommand.Application
                val grant = f.engine.authorizePrepare(f.caller, f.connection.token, command.capability, command.accountIds)
                val op = f.engine.submit(grant, "app-request", OperationSpec(command.canonicalCommand, tools.fingerprint(command, tools.prepareNavigation(command)), "app"))
                if (scenario == "changed") revision = "second"
                runner.run(op.id)
                runner.run(op.id)
                assertEquals(if (scenario == "ok") 1 else 0, calls)
                val succeeded = scenario in listOf("ok", "unchanged")
                assertEquals(if (succeeded) OperationState.SUCCEEDED else OperationState.FAILED, f.record(op).state)
                if (scenario == "rejected") {
                    val expected = if (name == "messages.set_reader_format") "reader_target_changed" else "navigation_unavailable"
                    assertEquals(expected, f.record(op).errorCode)
                    assertNull(f.record(op).resultJson)
                }
                if (scenario == "changed") assertFalse(f.record(op).commitAttempted)
                if (name == "messages.set_reader_format" && succeeded) {
                    val expectedDelivery = if (scenario == "ok") "format_requested" else "unchanged"
                    val result = McpJson.parseObject(f.record(op).resultJson!!)
                    assertEquals(mapOf("format" to "plain", "delivery" to expectedDelivery), result)
                }
                if (name == "settings.set" && scenario == "ok") {
                    assertEquals("accepted", McpJson.parseObject(f.record(op).resultJson!!)["delivery"])
                }
            }
        }
    }

    private class Fixture(
        val sendMode: PermissionMode = PermissionMode.ALLOW,
        val readMode: PermissionMode = PermissionMode.ALLOW,
        val authorizedAccounts: Set<String> = setOf(ACCOUNT),
    ) {
        val caller = CallerIdentity(12345, "test.control", 1, listOf("c".repeat(64)))
        var brokerAllowed = true
        val repository = MemoryRepository()
        private var nextSecret = 0L
        val engine = McpPolicyEngine(repository, { it == caller && brokerAllowed }, clock = { 1_000_000L },
            newSecret = { (++nextSecret).toString(16).padStart(64, '0') }, hasCachedBrokerGrant = { brokerAllowed })
        val backend = SyntheticBackend()
        val executor = MailToolExecutor(backend)
        val runner = McpOperationRunner(engine, backend, executor, Semaphore(1))
        val connection: ClaimedConnection

        init {
            engine.setEnabledLocally(true, 0)
            val ticket = engine.requestConnection(caller, "Agent")
            val row = engine.connectionRequestsForLocalUi().single()
            engine.approveConnectionLocally(ticket.requestId, row.createdAt, "Agent", policy())
            connection = engine.claimConnection(caller, ticket.requestId, ticket.proof)
        }

        fun policy(accounts: Set<String> = authorizedAccounts) = ConnectionPolicy.proposed(accounts).let {
            it.copy(permissions = it.permissions + mapOf(Capability.SEND to sendMode, Capability.READ to readMode, Capability.APPLICATION to PermissionMode.ALLOW))
        }

        fun command(name: String = "drafts.send"): MailCommand {
            val arguments = linkedMapOf<String, Any?>(
                "connection_token" to connection.token,
                "operation_id" to "synthetic-operation",
            )
            when (name) {
                "drafts.send" -> arguments.putAll(mapOf(
                    "account_id" to ACCOUNT, "folder_id" to "12", "message_id" to "34", "expected_version" to "version-1",
                ))
                "messages.read", "drafts.read" -> arguments.putAll(mapOf(
                    "account_id" to ACCOUNT, "folder_id" to "12", "message_id" to "34",
                ))
                "messages.search_remote" -> arguments.putAll(mapOf(
                    "account_id" to ACCOUNT, "folder_id" to "12", "query" to "body only", "include_matches" to true,
                ))
                "folders.list" -> arguments["account_id"] = ACCOUNT
                "accounts.list" -> Unit
                else -> error("unsupported fixture")
            }
            return McpToolCodec.parse(name, arguments) as MailCommand
        }

        suspend fun submit(command: MailCommand = command()): OperationView {
            val grant = engine.authorizePrepare(caller, connection.token, command.capability, command.accountIds)
            val fingerprint = if (command is MailCommand.Mutate) FINGERPRINT
                else executor.readFingerprint(command, grant.allowedAccountIds)
            return engine.submit(grant, "synthetic-operation", OperationSpec(command.canonicalCommand, fingerprint, "Synthetic"))
        }

        fun record(operation: OperationView): OperationRecord = repository.state.operations.getValue(operation.id)
    }

    private class MemoryRepository : PolicyRepository {
        var state = PolicyState()
            private set
        @Synchronized override fun <T> transact(change: (PolicyState) -> PolicyUpdate<T>): T =
            change(state).let { update -> state = update.state; update.value }
        @Synchronized fun changeOperation(id: String, change: (OperationRecord) -> OperationRecord) {
            state = state.copy(operations = state.operations + (id to change(state.operations.getValue(id))))
        }
    }

    private class SyntheticBackend : MailBackend {
        var writes = 0
        var reads = 0
        var preparations = 0
        var fingerprint = FINGERPRINT
        var lastScope = emptySet<String>()
        var beforePrepare: suspend () -> Unit = {}
        var beforeGate: suspend () -> Unit = {}
        var afterGate: suspend () -> Unit = {}
        var afterRead: suspend () -> Unit = {}
        var readRevision = FINGERPRINT
        var readBody = "Synthetic revision A"
        var targetDescriptions = 0

        override suspend fun describeTarget(access: MailAccess, key: MailKey): MailTarget {
            check(key.accountId in access.accountIds)
            check(key == MailKey(ACCOUNT, 12, 34))
            targetDescriptions++
            return MailTarget("Synthetic account", "Synthetic folder", "Synthetic")
        }

        override suspend fun listAccounts(access: MailAccess): List<MailAccount> {
            reads++
            lastScope = access.accountIds
            afterRead()
            return listOf(MailAccount(ACCOUNT, "Synthetic account", "test@example.invalid", emptyList()))
        }
        override suspend fun listFolders(access: MailAccess, accountId: String): List<MailFolder> {
            reads++
            lastScope = access.accountIds
            afterRead()
            return listOf(MailFolder(12, "Synthetic folder", "INBOX", 0))
        }
        override suspend fun search(access: MailAccess, accountId: String, query: MailQuery): MailPage = error("unused")
        override suspend fun read(access: MailAccess, key: MailKey, offset: Int, limit: Int): MailContent {
            check(key.accountId in access.accountIds)
            reads++
            val snapshot = MailContent(
                MailSummary(key, key.messageId, "Synthetic", emptyList(), emptyList(), 0, false, false, false),
                emptyList(), emptyList(), readBody, MailBodyFormat.PLAIN, offset, null, true,
                "version", emptyList(), readRevision,
            )
            afterRead()
            return snapshot
        }
        override suspend fun readDraft(access: MailAccess, key: MailKey, offset: Int, limit: Int): MailDraftContent {
            check(key.accountId in access.accountIds)
            reads++
            val snapshot = MailDraftContent(key, "version", 0, "Synthetic", emptyList(), emptyList(), emptyList(),
                readBody, MailBodyFormat.PLAIN, offset, null, emptyList(), readRevision)
            afterRead()
            return snapshot
        }

        override suspend fun prepare(access: MailAccess, mutation: MailMutation): PreparedMailOperation {
            preparations++
            lastScope = access.accountIds
            beforePrepare()
            return PreparedMailOperation(
                mutation, fingerprint, MailOperationSummary("send", ACCOUNT, "Synthetic"),
                "version-1", "source", "account-version", byteArrayOf(1, 2, 3),
            )
        }

        override suspend fun execute(
            access: MailAccess, prepared: PreparedMailOperation, commitGate: MailCommitGate,
        ): MailMutationReceipt {
            lastScope = access.accountIds
            beforeGate()
            val receipt = commitGate.commit(prepared.fingerprint) {
                writes++
                MailMutationReceipt("queued", outboxMessageId = 72)
            }
            // Models completion of the surrounding transaction, after the inner write callback.
            afterGate()
            return if (prepared.mutation is MailMutation.SearchRemote) MailMutationReceipt("search_failed") else receipt
        }
    }

    companion object {
        private const val ACCOUNT = "synthetic-account"
        private val FINGERPRINT = "a".repeat(64)
        private val OTHER_FINGERPRINT = "b".repeat(64)
    }
}
