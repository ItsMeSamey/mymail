package app.smallthings.email.feature.mcp.runtime

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.UserManager
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.Operation
import androidx.work.impl.WorkManagerImpl
import app.smallthings.email.core.preference.network.NetworkSettingsPreferenceManager
import app.smallthings.email.legacy.ReaderTestApp
import app.smallthings.email.legacy.ui.settings.LegacyMcpAppSettings
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsDataStore
import app.smallthings.email.legacy.view.ReaderImageStore
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.koin.core.context.GlobalContext
import org.koin.core.context.stopKoin
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import app.smallthings.email.feature.mcp.android.AndroidCallerIdentity
import app.smallthings.email.feature.mcp.android.AndroidCallerIdentityResolver
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.mcp.ui.McpUiOperationKind
import app.smallthings.email.feature.mcp.api.McpAppSettings
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.mailstore.StorageFilesProvider
import app.smallthings.email.legacy.mailstore.StorageFilesProviderFactory
import app.smallthings.email.legacy.ui.settings.general.StorageUsage
import app.smallthings.email.legacy.ui.settings.general.PackageBytes
import app.smallthings.email.legacy.ui.settings.general.StorageOverview
import app.smallthings.email.legacy.ui.settings.general.reconcileStorage
import app.smallthings.email.legacy.ui.settings.general.StorageUsageReader
import app.smallthings.email.feature.mcp.policy.CallerIdentity
import app.smallthings.email.feature.mcp.policy.OperationSpec
import app.smallthings.email.feature.mcp.tools.MailCommand
import app.smallthings.email.feature.mcp.tools.McpToolCodec
import app.smallthings.email.feature.mcp.backend.AttachmentPayloadRevision
import app.smallthings.email.feature.mcp.backend.AttachmentSnapshot
import app.smallthings.email.feature.mcp.backend.AttachmentSnapshotCache
import app.smallthings.email.feature.mcp.backend.AttachmentSnapshotKey
import app.smallthings.email.feature.mcp.backend.AttachmentSnapshotLocator
import app.smallthings.email.feature.mcp.backend.MailAccess
import app.smallthings.email.feature.mcp.backend.MailAttachment
import app.smallthings.email.feature.mcp.backend.MailAttachmentPage
import app.smallthings.email.feature.mcp.backend.MailBackend
import app.smallthings.email.feature.mcp.backend.MailCommitGate
import app.smallthings.email.feature.mcp.backend.MailMutation
import app.smallthings.email.feature.mcp.backend.MailMutationReceipt
import app.smallthings.email.feature.mcp.backend.MailOperationSummary
import app.smallthings.email.feature.mcp.backend.PreparedMailOperation
import app.smallthings.email.feature.mcp.backend.MailKey
import app.smallthings.email.feature.mcp.protocol.McpJson
import app.smallthings.email.feature.mcp.protocol.McpWire
import app.smallthings.email.feature.mcp.storage.DurableJsonFile
import app.smallthings.email.feature.mcp.storage.HostDirectoryOsShadow
import app.smallthings.email.feature.mcp.ui.DefaultMcpUiController
import app.smallthings.email.feature.mcp.ui.McpUiOutcome
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [HostDirectoryOsShadow::class])
class McpConsentLifecycleTest {
    private lateinit var directory: File
    private lateinit var context: Context
    private lateinit var caller: AndroidCallerIdentity
    private lateinit var existing: AndroidCallerIdentity
    private var sequence = 0

    @Suppress("DEPRECATION")
    @Before fun setUp() {
        directory = Files.createTempDirectory("mail-consent-test").toFile()
        val manager = mock<PackageManager>()
        val uid = android.os.Process.myUid() + 1
        register(manager, uid, "example.synthetic.runner", "Synthetic runner")
        register(manager, uid + 1, "example.synthetic.existing", "Existing client")
        val users = mock<UserManager>()
        whenever(users.isUserUnlocked).thenReturn(true)

        context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = directory
            override fun getPackageManager(): PackageManager = manager
            override fun getSystemService(name: String): Any? =
                if (name == Context.USER_SERVICE) users else super.getSystemService(name)
        }
        val resolver = AndroidCallerIdentityResolver(context)
        caller = checkNotNull(resolver.resolve(uid))
        existing = checkNotNull(resolver.resolve(uid + 1))
    }

    @Suppress("DEPRECATION")
    private fun register(manager: PackageManager, uid: Int, name: String, label: String) {
        val signing = mock<SigningInfo>()
        whenever(signing.apkContentsSigners).thenReturn(arrayOf(Signature(byteArrayOf(1, 2, 3))))
        val appInfo = ApplicationInfo().also { it.uid = uid; it.enabled = true }
        val pkg = PackageInfo().also {
            it.packageName = name
            it.applicationInfo = appInfo
            it.firstInstallTime = 1000
            it.signingInfo = signing
        }
        whenever(manager.getPackagesForUid(uid)).thenReturn(arrayOf(name))
        whenever(manager.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES)).thenReturn(pkg)
        whenever(manager.getApplicationLabel(appInfo)).thenReturn(label)
    }

    @After fun tearDown() { directory.deleteRecursively() }

    private suspend fun newRuntime(
        accounts: LegacyAccountManager = FakeLegacyAccountManager(),
        storage: StorageUsageReader? = null,
        appSettings: McpAppSettings? = null,
        appOverview: (suspend (Set<String>) -> StorageOverview)? = null,
        backend: MailBackend = mock(),
    ): McpRuntime {
        val settings = appSettings ?: mock<McpAppSettings>().also {
            whenever(it.read(null, "theme")).thenReturn("dark")
        }
        whenever(backend.listAccounts(any())).thenReturn(emptyList())
        return McpRuntime(context, backend, accounts, McpApplicationTools(settings, mock()), storageUsage = storage, appStorageOverview = appOverview)
    }

    private suspend fun state(runtime: McpRuntime, revision: Long, cutoff: Long, granted: Boolean) {
        val wire = JSONObject(runtime.accessState(caller, null))
        assertEquals(setOf("revision", "revoked_through", "granted"), wire.keys().asSequence().toSet())
        assertEquals(revision.toString(), wire.get("revision"))
        assertEquals(cutoff.toString(), wire.get("revoked_through"))
        assertEquals(granted, wire.get("granted"))
    }

    private suspend fun request(runtime: McpRuntime): String {
        assertNotNull(runtime.requestConsent(caller))
        return runtime.brokers.pendingForLocalUi().single().nonce
    }

    private suspend fun tool(runtime: McpRuntime, name: String, args: Map<String, Any?>): JSONObject {
        return rpc(runtime, "tools/call", mapOf("name" to name, "arguments" to args)).getJSONObject("structuredContent")
    }

    private suspend fun rpc(runtime: McpRuntime, method: String, params: Map<String, Any?>): JSONObject {
        val meta = mapOf("io.modelcontextprotocol/protocolVersion" to McpWire.VERSION,
            "io.modelcontextprotocol/clientCapabilities" to emptyMap<String, String>())
        val id = "case-${++sequence}"
        val message = McpJson.encode(mapOf("jsonrpc" to "2.0", "id" to id, "method" to method,
            "params" to params + ("_meta" to meta)))
        val reply = JSONObject(runtime.rpc(caller, message))
        assertEquals(id, reply.getString("id"))
        return reply.getJSONObject("result")
    }

    private suspend fun session(runtime: McpRuntime): JSONObject {
        val ticket = tool(runtime, "connection.request", mapOf("label" to "Synthetic runner"))
        assertEquals("approved", ticket.getString("status"))
        return tool(runtime, "connection.claim", mapOf("request_id" to ticket.getString("request_id"),
            "proof" to ticket.getString("proof")))
    }

    private suspend fun read(runtime: McpRuntime, session: JSONObject) = tool(runtime, "settings.get",
        mapOf("connection_token" to session.getString("connection_token"), "key" to "theme"))

    @Test @Config(sdk = [35])
    fun accountSyncReusesExistingSessionAndReceiptsAcrossRestartAndCancelsOnRevoke() =
        checkDurableOperation("accounts.sync", emptyMap(), McpUiOperationKind.SYNC_ACCOUNT, "accepted")

    @Test @Config(sdk = [35])
    fun moveReusesExistingConsentAndReceiptsAcrossRestartAndCancelsOnRevoke() =
        checkDurableOperation(
            "messages.move", mapOf("folder_id" to "11", "message_id" to "3", "destination_role" to "trash"),
            McpUiOperationKind.MOVE, "queued",
        )

    @Suppress("DEPRECATION")
    private fun checkDurableOperation(
        name: String,
        arguments: Map<String, String>,
        kind: McpUiOperationKind,
        receiptStatus: String,
    ) = runBlocking {
        val previous = WorkManagerImpl.getInstance()
        val scheduler = mock<WorkManagerImpl>()
        val future = mock<ListenableFuture<Operation.State.SUCCESS>>()
        whenever(future.get()).thenReturn(Operation.SUCCESS)
        val enqueued = mock<Operation>()
        whenever(enqueued.result).thenReturn(future)
        whenever(scheduler.enqueueUniqueWork(any(), eq(ExistingWorkPolicy.KEEP), any<OneTimeWorkRequest>())).thenReturn(enqueued)
        WorkManagerImpl.setDelegate(scheduler)
        try {
            val account = UiFakeLegacyAccount.create().copy(isFinishedSetup = true)
            val id = account.id.toString()
            val accounts = FakeLegacyAccountManager(listOf(account))
            val backend = mock<MailBackend>()
            var dispatches = 0
            whenever(backend.prepare(any(), any())).thenAnswer {
                val mutation = it.getArgument<MailMutation>(1)
                assertEquals(id, mutation.accountId)
                if (kind == McpUiOperationKind.MOVE) {
                    val move = mutation as MailMutation.Move
                    assertEquals(FolderRole.TRASH, move.destinationRole)
                    assertEquals(MailKey(id, 11, 3), move.key)
                    assertTrue(it.getArgument<MailAccess>(0).mayMoveToTrash)
                } else {
                    assertTrue(mutation is MailMutation.SyncAccount)
                }
                PreparedMailOperation(mutation, "c".repeat(64), MailOperationSummary(name, id, null),
                    null, null, "fixture", null)
            }
            whenever(backend.execute(any(), any(), any())).thenAnswer {
                val prepared = it.getArgument<PreparedMailOperation>(1)
                if (prepared.mutation is MailMutation.Move) assertTrue(it.getArgument<MailAccess>(0).mayMoveToTrash)
                it.getArgument<MailCommitGate>(2).commit(prepared.fingerprint) {
                    dispatches++
                    MailMutationReceipt(receiptStatus)
                }
            }
            var runtime = newRuntime(accounts, backend = backend)
            assertEquals(McpUiOutcome.APPLIED, DefaultMcpUiController(runtime).approveBroker(request(runtime)))
            val token = mapOf("connection_token" to session(runtime).getString("connection_token"))
            runtime = newRuntime(accounts, backend = backend)
            val engine = runtime.engine()
            engine.setEnabledLocally(false, engine.globalPolicyForLocalUi().revision)
            assertTrue(engine.isEnabled())
            assertEquals("dark", tool(runtime, "settings.get", token + ("key" to "theme")).getString("value"))
            val request = token + arguments + mapOf("operation_id" to "operation-1", "account_id" to id)
            assertEquals("denied", tool(runtime, name, request + ("account_id" to "unrelated")).getString("error"))
            assertEquals("ready", tool(runtime, name, request).getString("status"))
            assertEquals("ready", tool(runtime, name, request).getString("status"))
            val first = engine.readyOperationsForLocalWorker().single()
            assertEquals(kind, runtime.operationKind(first))
            runtime.runOperation(first.id)
            runtime.runOperation(first.id)
            runtime = newRuntime(accounts, backend = backend)
            val receipt = tool(runtime, name, request)
            assertEquals("succeeded", receipt.getString("status"))
            assertEquals(receiptStatus, receipt.getJSONObject("result").getString("status"))
            assertEquals(receiptStatus, tool(runtime, "operations.status", token + ("operation_id" to "operation-1"))
                .getJSONObject("result").getString("status"))
            assertEquals(1, dispatches)
            assertEquals("ready", tool(runtime, name, request + ("operation_id" to "operation-2")).getString("status"))
            val pending = runtime.engine().readyOperationsForLocalWorker().single()
            val grant = runtime.brokers.grantsForLocalUi().single()
            assertEquals(McpUiOutcome.APPLIED, DefaultMcpUiController(runtime).revokeBroker(grant.id, grant.revision))
            runtime = newRuntime(accounts, backend = backend)
            runtime.runOperation(pending.id)
            assertEquals("CANCELLED", runtime.engine().operationForLocalUi(pending.id).state.name)
            assertEquals("denied", tool(runtime, name, request).getString("error"))
            assertEquals(1, dispatches)
        } finally {
            WorkManagerImpl.setDelegate(previous)
        }
    }

    @Suppress("DEPRECATION")
    @Test @Config(sdk = [35], application = ReaderTestApp::class)
    fun approvedCacheLimitUsesTheNativePreferenceOwnerAndEvictsLocalFiles() = runBlocking {
        val previous = WorkManagerImpl.getInstance()
        val scheduler = mock<WorkManagerImpl>()
        val future = mock<ListenableFuture<Operation.State.SUCCESS>>()
        whenever(future.get()).thenReturn(Operation.SUCCESS)
        val enqueued = mock<Operation>()
        whenever(enqueued.result).thenReturn(future)
        whenever(scheduler.enqueueUniqueWork(any(), eq(ExistingWorkPolicy.KEEP), any<OneTimeWorkRequest>())).thenReturn(enqueued)
        WorkManagerImpl.setDelegate(scheduler)
        try {
            val accounts = FakeLegacyAccountManager()
            val native = GlobalContext.get().get<GeneralSettingsDataStore>()
            val owner = GlobalContext.get().get<NetworkSettingsPreferenceManager>()
            val api = LegacyMcpAppSettings({ native }, accounts, mock(), context.resources)
            val runtime = newRuntime(accounts, appSettings = api)
            assertEquals(McpUiOutcome.APPLIED, DefaultMcpUiController(runtime).approveBroker(request(runtime)))
            val token = mapOf("connection_token" to session(runtime).getString("connection_token"))
            val key = "remoteImageCacheSizeMiB"
            val keys = mutableListOf<String>()
            var offset = 0
            do {
                val page = tool(runtime, "settings.list", token + mapOf("offset" to offset, "limit" to 10))
                val rows = page.getJSONArray("keys")
                for (row in 0 until rows.length()) keys += rows.getString(row)
                offset = if (page.isNull("next_offset")) -1 else page.getInt("next_offset")
            } while (offset >= 0)
            assertTrue(key in keys)
            val args = token + ("key" to key)
            val schema = tool(runtime, "settings.describe", args)
            assertEquals("application", schema.getString("scope"))
            val choices = schema.getJSONArray("choices")
            assertEquals(listOf("16", "32", "64", "128", "256"), (0 until choices.length()).map(choices::getString))
            assertEquals("64", tool(runtime, "settings.get", args).getString("value"))

            val isolated = object : ContextWrapper(context) {
                override fun getApplicationContext(): Context = this
                override fun getCacheDir() = directory
            }
            val images = ReaderImageStore(isolated) { owner }
            val cache = images.cache
            withTimeout(5_000) { images.cacheRevisions.first { it > 0 } }
            val url = "https://example.invalid/fixture.png"
            val chunk = ByteArray(1024 * 1024)
            for (message in listOf("older", "newer")) {
                checkNotNull(cache.writer(message, url, "image/png", 9L * chunk.size)).use { writer ->
                    repeat(9) { assertTrue(writer.append(chunk, 0, chunk.size)) }
                    assertTrue(writer.finish { true })
                }
            }
            assertTrue(cache.contains("older", url))
            assertTrue(cache.contains("newer", url))
            val before = images.cacheRevisions.value
            val pending = tool(runtime, "settings.set", args + mapOf("operation_id" to "quota", "value" to "16"))
            assertEquals("ready", pending.getString("status"))
            val work = argumentCaptor<OneTimeWorkRequest>()
            verify(scheduler).enqueueUniqueWork(any(), eq(ExistingWorkPolicy.KEEP), work.capture())
            // Use the registered producer's exact work input and the normal worker entry in this isolated runtime.
            runtime.runOperation(checkNotNull(work.firstValue.workSpec.input.getString(McpOperationWorker.OPERATION_ID)))
            val receipt = tool(runtime, "operations.status", token + ("operation_id" to "quota"))
            assertEquals("succeeded", receipt.getString("status"))
            assertEquals("16", receipt.getJSONObject("result").getString("value"))
            assertEquals("16", native.getString(key, null))
            assertEquals("16", tool(runtime, "settings.get", args).getString("value"))
            withTimeout(5_000) { images.cacheRevisions.first { it > before } }
            assertFalse(cache.contains("older", url))
            assertTrue(cache.contains("newer", url))
            native.putString(key, "64")
            assertEquals("64", tool(runtime, "settings.get", args).getString("value"))
        } finally {
            WorkManagerImpl.setDelegate(previous)
            stopKoin()
        }
    }

    @Test @Config(sdk = [35])
    fun approvedStorageReadUsesSettingsMeasurementsAndKeepsTheExistingSession() = runBlocking {
        val first = UiFakeLegacyAccount.create().copy(isFinishedSetup = true)
        val other = UiFakeLegacyAccount.create(id = AccountIdFactory.create())
        val accounts = FakeLegacyAccountManager(listOf(first, other))
        val cache = File(directory, "images").apply { mkdir() }
        File(cache, "cached").writeBytes(ByteArray(17))
        val visited = mutableListOf<AccountId>()
        val files = object : StorageFilesProviderFactory {
            override fun createStorageFilesProvider(accountId: AccountId): StorageFilesProvider {
                visited += accountId
                return object : StorageFilesProvider {
                    override fun getDatabaseFile() = File(directory, "$accountId.db")
                    override fun getAttachmentDirectory() = File(directory, "$accountId-attachments")
                }
            }
        }
        for ((id, bytes) in listOf(first.id to 13, other.id to 29)) {
            val store = files.createStorageFilesProvider(id)
            store.getDatabaseFile().writeBytes(ByteArray(bytes))
            val attachments = store.getAttachmentDirectory().apply { mkdir() }
            File(attachments, "cached").writeBytes(ByteArray(bytes + 1))
        }
        val storage = StorageUsageReader(accounts, files) { cache }
        assertEquals(StorageUsage(42, 44, 17), storage.readLocal())
        var scans = 0
        var changeDuringRead = false
        val appOverview: suspend (Set<String>) -> StorageOverview = { ids ->
            scans++
            assertEquals(setOf(first.id.toString(),other.id.toString()),ids)
            if (changeDuringRead) accounts.updateSync(other.id) { it.copy(isFinishedSetup = false) }
            reconcileStorage(PackageBytes(40,700,100),30,100,200,100,60,emptyMap(), installVolume = PackageBytes(40,400,80))
        }
        var runtime = newRuntime(accounts, storage, appOverview = appOverview)
        val controller = DefaultMcpUiController(runtime)
        assertEquals(McpUiOutcome.APPLIED, controller.approveBroker(request(runtime)))
        val retired = session(runtime)
        runtime.accessState(caller, 1)
        assertEquals(McpUiOutcome.APPLIED, controller.approveBroker(request(runtime)))
        val original = session(runtime)
        val token = mapOf("connection_token" to original.getString("connection_token"))
        val engine = runtime.engine()
        val list = McpToolCodec.parse("accounts.list", token) as MailCommand.ListAccounts
        val who = CallerIdentity(caller.uid, caller.packageName, caller.firstInstallTime, caller.signerHashes)
        val grantForList = engine.authorizePrepare(who, original.getString("connection_token"), list.capability, list.accountIds)
        val fingerprint = MailLocalPreview.readFingerprint(list, grantForList.allowedAccountIds)
        val prior = engine.submit(grantForList, "prior-list", OperationSpec(list.canonicalCommand, fingerprint, "List accounts"))
        runtime.runOperation(prior.id)
        val receipt = tool(runtime, "operations.status", token + ("operation_id" to "prior-list"))
        assertEquals("succeeded", receipt.getString("status"))

        val names = mutableListOf<String>()
        var cursor: String? = null
        do {
            val page = rpc(runtime, "tools/list", cursor?.let { mapOf("cursor" to it) }.orEmpty())
            val tools = page.getJSONArray("tools")
            for (index in 0 until tools.length()) names += tools.getJSONObject(index).getString("name")
            cursor = if (page.has("nextCursor")) page.getString("nextCursor") else null
        } while (cursor != null)
        assertEquals(1, names.count { it == "storage.usage" })
        assertTrue("settings.set" in names)
        suspend fun assertUsage(database: Long, attachments: Long, images: Long?) {
            val result = tool(runtime, "storage.usage", token)
            assertEquals(setOf("mail_database_bytes", "attachment_bytes", "remote_image_cache_bytes"),
                result.keys().asSequence().toSet())
            assertEquals(database, result.getLong("mail_database_bytes"))
            assertEquals(attachments, result.getLong("attachment_bytes"))
            if (images == null) assertTrue(result.isNull("remote_image_cache_bytes"))
            else assertEquals(images.toLong(), result.getLong("remote_image_cache_bytes"))
        }
        visited.clear()
        assertUsage(13, 14, null)
        assertEquals("denied", tool(runtime, "storage.usage", token + ("view" to "app")).getString("error"))
        assertEquals(0, scans)
        assertEquals(listOf(first.id), visited)

        accounts.updateSync(other.id) { it.copy(isFinishedSetup = true) }
        runtime = newRuntime(accounts, storage, appOverview = appOverview)
        assertEquals(original.getString("connection_id"), session(runtime).getString("connection_id"))
        val journal = File(directory, "email-mcp/policy.json")
        val approvals = File(directory, "email-mcp/brokers.json")
        val before = journal.readBytes()
        val priorApprovals = approvals.readBytes()
        assertUsage(42, 44, 17)
        val whole = tool(runtime, "storage.usage", token + ("view" to "app"))
        assertEquals(740L, whole.getLong("total_bytes"))
        assertEquals(700L, whole.getLong("data_bytes"))
        assertEquals(100L, whole.getLong("cache_bytes"))
        val install = whole.getJSONObject("install_volume")
        assertEquals(440L, install.getLong("total_bytes"))
        assertEquals(400L, install.getLong("data_bytes"))
        assertEquals(80L, install.getLong("cache_bytes"))
        assertEquals(40L, install.getLong("app_bytes"))
        assertEquals(8, whole.getJSONObject("categories").length())
        assertEquals(200L, whole.getJSONObject("categories").getLong("other_data"))
        assertTrue(whole.getBoolean("breakdown_matches_total"))
        assertFalse(whole.getBoolean("estimated"))
        assertEquals(1, scans)
        changeDuringRead = true
        assertEquals("denied", tool(runtime, "storage.usage", token + ("view" to "app")).getString("error"))
        accounts.updateSync(other.id) { it.copy(isFinishedSetup = true) }
        assertArrayEquals(before, journal.readBytes())
        assertArrayEquals(priorApprovals, approvals.readBytes())
        assertEquals(receipt.getString("status"),
            tool(runtime, "operations.status", token + ("operation_id" to "prior-list")).getString("status"))
        assertEquals("denied", read(runtime, retired).getString("error"))
        assertEquals("dark", read(runtime, original).getString("value"))
        val grant = runtime.brokers.grantsForLocalUi().single()
        assertEquals(McpUiOutcome.APPLIED, DefaultMcpUiController(runtime).revokeBroker(grant.id, grant.revision))
        visited.clear()
        assertEquals("denied", tool(runtime, "storage.usage", token).getString("error"))
        assertTrue(visited.isEmpty())
    }

    @Test @Config(sdk = [35])
    fun modernAccessReadsStayPassiveAndApprovedSessionsSurviveRestartUntilRevoked() = runBlocking {
        var runtime = newRuntime()
        assertFalse(runtime.hasAccess(caller))
        state(runtime, 0, 0, false)
        assertTrue(runtime.brokers.pendingForLocalUi().isEmpty())
        val dismissed = request(runtime)
        assertEquals(McpUiOutcome.APPLIED, DefaultMcpUiController(runtime).denyBroker(dismissed))
        assertFalse(runtime.hasAccess(caller))
        state(runtime, 1, 0, false)
        assertTrue(runtime.brokers.pendingForLocalUi().isEmpty())

        val pending = request(runtime)
        runtime.accessState(caller, 2)
        assertNull(runtime.brokers.consent(pending))
        val current = request(runtime)
        assertEquals(McpUiOutcome.APPLIED, DefaultMcpUiController(runtime).approveBroker(current))
        val original = session(runtime)
        assertEquals("dark", read(runtime, original).getString("value"))
        runtime = newRuntime()
        assertTrue(runtime.hasAccess(caller))
        state(runtime, 3, 2, true)
        val resumed = session(runtime)
        assertEquals(original.getString("connection_id"), resumed.getString("connection_id"))
        assertNotEquals(original.getString("connection_token"), resumed.getString("connection_token"))
        assertEquals("dark", read(runtime, original).getString("value"))
        assertEquals("dark", read(runtime, resumed).getString("value"))

        val grant = runtime.brokers.grantsForLocalUi().single()
        assertEquals(McpUiOutcome.APPLIED, DefaultMcpUiController(runtime).revokeBroker(grant.id, grant.revision))
        runtime = newRuntime()
        assertFalse(runtime.hasAccess(caller))
        state(runtime, 3, 3, false)
        assertTrue(runtime.brokers.pendingForLocalUi().isEmpty())
        assertEquals(McpUiOutcome.APPLIED, DefaultMcpUiController(runtime).approveBroker(request(runtime)))
        runtime.accessState(caller, 3)
        state(runtime, 4, 3, true)
        assertEquals("denied", read(runtime, original).getString("error"))
        assertEquals("denied", read(runtime, resumed).getString("error"))
        assertEquals("dark", read(runtime, session(runtime)).getString("value"))
    }

    @Test @Config(sdk = [35])
    fun revokedAttachmentSessionCannotReadEvenWhenItsDecodedBytesAreStillCached() = runBlocking {
        val account = UiFakeLegacyAccount.create().copy(isFinishedSetup = true)
        val accounts = FakeLegacyAccountManager(listOf(account))
        val cache = AttachmentSnapshotCache { 0 }
        val version = "a".repeat(64)
        var visits = 0
        var decodes = 0
        val attachment = MailAttachment("fixture.txt", "text/plain", 3, "b".repeat(64))
        val backend = object : MailBackend by mock<MailBackend>() {
            override suspend fun readAttachment(
                access: MailAccess, key: MailKey, version: String, index: Int, offset: Int, limit: Int,
            ): MailAttachmentPage {
                assertEquals(setOf(account.id.toString()), access.accountIds)
                visits++
                val id = AttachmentSnapshotKey(AttachmentSnapshotLocator(key, version, index), 1L, attachment,
                    "binary", AttachmentPayloadRevision.Memory("fixture"))
                val page = cache.getOrLoad(id) {
                    decodes++
                    AttachmentSnapshot(attachment, byteArrayOf(1, 2, 3))
                }.page(offset, limit)
                return MailAttachmentPage(key, version, index, attachment, offset, page.nextOffset, page.bytes, "", null)
            }
        }
        var runtime = newRuntime(accounts, backend = backend)
        assertEquals(McpUiOutcome.APPLIED, DefaultMcpUiController(runtime).approveBroker(request(runtime)))
        val original = session(runtime).getString("connection_token")
        suspend fun page(token: String, offset: Int) = tool(runtime, "attachments.read", mapOf(
            "account_id" to account.id.toString(), "folder_id" to "1", "message_id" to "2",
            "expected_version" to version, "attachment_index" to 0, "byte_offset" to offset,
            "byte_limit" to 1, "connection_token" to token,
        ))
        assertEquals("AQ==", page(original, 0).getString("data_base64"))
        val grant = runtime.brokers.grantsForLocalUi().single()
        assertEquals(McpUiOutcome.APPLIED, DefaultMcpUiController(runtime).revokeBroker(grant.id, grant.revision))
        assertEquals(3, cache.retainedBytes)
        runtime = newRuntime(accounts, backend = backend)
        assertEquals(McpUiOutcome.APPLIED, DefaultMcpUiController(runtime).approveBroker(request(runtime)))
        assertEquals("denied", page(original, 1).getString("error"))
        assertEquals(1, visits)
        assertEquals("Ag==", page(session(runtime).getString("connection_token"), 1).getString("data_base64"))
        assertEquals(2, visits)
        assertEquals(1, decodes)
    }

    @Test @Config(sdk = [28])
    fun historicalPairingRemainsRemovableAndOnlyApprovedAppsAreConnectedAfterCancel() = runBlocking {
        fun legacyRow(app: AndroidCallerIdentity, revision: Long) = mapOf(
            "caller" to mapOf("uid" to app.uid, "package" to app.packageName, "installed" to app.firstInstallTime,
                "signers" to app.signerHashes),
            "label" to app.label, "revision" to revision, "allowed" to true,
        )
        val file = DurableJsonFile(File(directory, "email-mcp/brokers.json"), 256 * 1024, 10000)
        file.write(mapOf("revision" to 21, "grants" to listOf(
            legacyRow(caller, 18), legacyRow(existing, 21) + ("full_access" to true),
        )))
        val runtime = newRuntime()
        val controller = DefaultMcpUiController(runtime)
        suspend fun assertClassified() {
            controller.refresh()
            val snapshot = controller.snapshots.value
            assertEquals(existing.packageName, snapshot.brokers.single().broker.packageName)
            assertEquals(caller.packageName, snapshot.savedPairings.single().grant.broker.packageName)
            assertTrue(snapshot.pendingBrokers.isEmpty())
            assertTrue(snapshot.availableBrokers.isEmpty())
        }
        assertClassified()
        assertNull(controller.snapshots.value.savedPairings.single().available)
        assertFalse(runtime.hasAccess(caller))
        assertTrue(runtime.hasAccess(existing))
        assertClassified()
        val choice = checkNotNull(controller.snapshots.value.savedPairings.single().available)
        val ticket = checkNotNull(controller.beginBrokerReview(choice.selector))
        controller.refresh()
        assertEquals(ticket, controller.snapshots.value.pendingBrokers.single())
        assertTrue(controller.snapshots.value.savedPairings.isEmpty())
        assertTrue(controller.snapshots.value.availableBrokers.isEmpty())
        assertEquals(existing.packageName, controller.snapshots.value.brokers.single().broker.packageName)
        assertEquals(McpUiOutcome.APPLIED, controller.denyBroker(ticket.nonce))
        assertClassified()
        state(runtime, 1, 0, false)
        val pairing = controller.snapshots.value.savedPairings.single().grant
        assertEquals(McpUiOutcome.APPLIED, controller.revokeBroker(pairing.id, pairing.revision))
        val restarted = newRuntime()
        val refreshed = DefaultMcpUiController(restarted)
        refreshed.refresh()
        assertTrue(refreshed.snapshots.value.savedPairings.isEmpty())
        assertEquals(existing.packageName, refreshed.snapshots.value.brokers.single().broker.packageName)
        assertTrue(restarted.hasAccess(existing))
        state(restarted, 1, 1, false)
    }

    @Test @Config(sdk = [28])
    fun approvingLocallyReconnectsAcrossRestartAndOffRequiresAnotherLocalDecision() = runBlocking {
        var runtime = newRuntime()
        suspend fun reviewInSettings() {
            val controller = DefaultMcpUiController(runtime)
            controller.refresh()
            assertTrue(controller.snapshots.value.pendingBrokers.isEmpty())
            val app = controller.snapshots.value.availableBrokers.single()
            val review = checkNotNull(controller.beginBrokerReview(app.selector))
            assertEquals(caller.packageName, review.broker.packageName)
            assertEquals(McpUiOutcome.APPLIED, controller.approveBroker(review.nonce))
        }
        assertFalse(runtime.hasAccess(caller))
        reviewInSettings()
        state(runtime, 1, 0, true)
        val previous = session(runtime)
        runtime = newRuntime()
        assertTrue(runtime.hasAccess(caller))
        assertEquals("dark", read(runtime, previous).getString("value"))
        assertEquals(previous.getString("connection_id"), session(runtime).getString("connection_id"))
        runtime.accessState(caller, 1)
        assertFalse(runtime.hasAccess(caller))
        state(runtime, 1, 1, false)
        assertTrue(runtime.brokers.pendingForLocalUi().isEmpty())
        reviewInSettings()
        state(runtime, 2, 1, true)
        assertEquals("denied", read(runtime, previous).getString("error"))
        assertEquals("dark", read(runtime, session(runtime)).getString("value"))
    }

    @Test @Config(sdk = [28])
    fun legacyReviewIsAnExplicitActionAndCancelLeavesTheAppUnapproved() = runBlocking {
        val runtime = newRuntime()
        val controller = DefaultMcpUiController(runtime)
        assertFalse(runtime.hasAccess(caller))
        assertFalse(runtime.hasAccess(caller))
        controller.refresh()
        val available = controller.snapshots.value.availableBrokers.single()
        assertTrue(controller.snapshots.value.pendingBrokers.isEmpty())
        assertTrue(controller.snapshots.value.brokers.isEmpty())
        state(runtime, 0, 0, false)

        val review = checkNotNull(controller.beginBrokerReview(available.selector))
        assertNull(controller.beginBrokerReview(available.selector))
        state(runtime, 1, 0, false)
        assertEquals(McpUiOutcome.APPLIED, controller.denyBroker(review.nonce))
        controller.refresh()
        assertTrue(controller.snapshots.value.pendingBrokers.isEmpty())
        assertTrue(controller.snapshots.value.brokers.isEmpty())
        assertNull(controller.brokerConsent(review.nonce))
        assertFalse(runtime.hasAccess(caller))
        state(runtime, 1, 0, false)

        controller.refresh()
        val next = controller.snapshots.value.availableBrokers.single()
        val issued = checkNotNull(controller.beginBrokerReview(next.selector))
        runtime.accessState(caller, 2)
        assertFalse(runtime.hasAccess(caller))
        assertEquals(McpUiOutcome.STALE, controller.approveBroker(issued.nonce))
        state(runtime, 2, 2, false)
        assertTrue(runtime.brokers.pendingForLocalUi().isEmpty())
    }
}
