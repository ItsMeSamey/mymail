package app.smallthings.email.feature.mcp.runtime

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.UserManager
import app.smallthings.email.feature.mcp.android.AndroidCallerIdentity
import app.smallthings.email.feature.mcp.android.AndroidCallerIdentityResolver
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.mcp.api.McpAppSettings
import app.smallthings.email.feature.mcp.backend.MailBackend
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

    private suspend fun newRuntime(): McpRuntime {
        val settings = mock<McpAppSettings>()
        whenever(settings.read(null, "theme")).thenReturn("dark")
        val backend = mock<MailBackend>()
        whenever(backend.listAccounts(any())).thenReturn(emptyList())
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.findAll()).thenReturn(emptyList())
        return McpRuntime(context, backend, accounts, McpApplicationTools(settings, mock()), connectedAccountIds = { emptySet() })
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

    private suspend fun tool(runtime: McpRuntime, name: String, args: Map<String, String>): JSONObject {
        val meta = mapOf("io.modelcontextprotocol/protocolVersion" to McpWire.VERSION,
            "io.modelcontextprotocol/clientCapabilities" to emptyMap<String, String>())
        val id = "case-${++sequence}"
        val message = McpJson.encode(mapOf("jsonrpc" to "2.0", "id" to id, "method" to "tools/call",
            "params" to mapOf("name" to name, "arguments" to args, "_meta" to meta)))
        val reply = JSONObject(runtime.rpc(caller, message))
        assertEquals(id, reply.getString("id"))
        return reply.getJSONObject("result").getJSONObject("structuredContent")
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
