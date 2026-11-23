package app.smallthings.email.feature.mcp.fixture

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.feature.mcp.android.AndroidCallerIdentityResolver
import app.smallthings.email.feature.mcp.policy.Capability
import app.smallthings.email.feature.mcp.policy.CallerIdentity
import app.smallthings.email.feature.mcp.policy.ConnectionPolicy
import app.smallthings.email.feature.mcp.policy.PermissionMode
import app.smallthings.email.feature.mcp.protocol.McpJson
import app.smallthings.email.feature.mcp.protocol.McpWire
import app.smallthings.email.mcp.fixture.ITestBroker
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * One isolated, bounded sequence. All remote requests traverse another installed UID.
 * Run only this class after verifying the three test APK identities and merged manifests.
 */
@RunWith(AndroidJUnit4::class)
class McpCrossUidBinderTest {
    private val sequence = AtomicInteger()

    @Test(timeout = 45_000)
    fun realBinderUsesInstalledCallerAndConnectionPolicy() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == McpFixtureApplication.PACKAGE)
        val app = context.applicationContext as McpFixtureApplication
        assertTrue(context.applicationInfo.flags and ApplicationInfo.FLAG_TEST_ONLY != 0)
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.INTERNET))
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE))
        val discovered = context.packageManager.queryIntentServices(Intent(McpWire.DISCOVERY_ACTION), 0)
        assertFalse(discovered.any { it.serviceInfo.packageName == context.packageName })
        val uidA = context.packageManager.getApplicationInfo(BROKER_A, 0).uid
        val uidB = context.packageManager.getApplicationInfo(BROKER_B, 0).uid
        assertNotEquals(Process.myUid(), uidA)
        assertNotEquals(Process.myUid(), uidB)
        assertNotEquals(uidA, uidB)
        assertEquals(PackageManager.SIGNATURE_MATCH, context.packageManager.checkSignatures(Process.myUid(), uidA))
        assertEquals(PackageManager.SIGNATURE_MATCH, context.packageManager.checkSignatures(Process.myUid(), uidB))

        // These are fixture-only processes. A reused dirty fixture must fail before granting anything.
        val engine = app.runtime.engine()
        assertFalse(engine.isEnabled())
        assertTrue(app.runtime.brokers.grantsForLocalUi().isEmpty())
        assertEquals(0, app.backend.writes.get())

        Broker(context, BROKER_A).use { first ->
            Broker(context, BROKER_B).use { second ->
                val access = first.invoke(0)
                assertEquals(McpWire.CONSENT_REQUIRED, access.getInt("status"))
                assertEquals(uidA, access.getInt("broker_uid"))
                val consent = first.invoke(1)
                assertEquals(McpWire.OK, consent.getInt("status"))
                assertTrue(consent.getBoolean("has_consent"))
                assertEquals(context.packageName, consent.getString("creator_package"))
                assertEquals(Process.myUid(), consent.getInt("creator_uid"))
                if (Build.VERSION.SDK_INT >= 31) {
                    assertTrue(consent.getBoolean("immutable"))
                    assertTrue(consent.getBoolean("activity"))
                }
                assertEquals(McpWire.CONSENT_REQUIRED, second.invoke(0).getInt("status"))
                approveSyntheticBroker(app, uidA)
                approveSyntheticBroker(app, uidB)
                val global = engine.globalPolicyForLocalUi()
                engine.setEnabledLocally(true, global.revision)
                assertEquals(McpWire.OK, first.invoke(0).getInt("status"))
                assertEquals(McpWire.OK, second.invoke(0).getInt("status"))

                val requested = call(first, "connection.request", mapOf("label" to "Binder fixture"))
                val requestId = requested.getString("request_id")
                val proof = requested.getString("proof")
                val pending = engine.connectionRequestsForLocalUi().single { it.id == requestId }
                assertEquals(uidA, pending.caller.uid)
                engine.approveConnectionLocally(requestId, pending.createdAt, "Binder fixture", policy(PermissionMode.DENY))
                val claim = call(first, "connection.claim", mapOf("request_id" to requestId, "proof" to proof))
                val token = claim.getString("connection_token")
                val connectionId = claim.getString("connection_id")
                assertEquals(64, token.length)
                assertEquals("already_claimed", call(first, "connection.claim",
                    mapOf("request_id" to requestId, "proof" to proof)).getString("error"))
                assertEquals("denied", call(second, "accounts.list", mapOf("connection_token" to token)).getString("error"))

                val accounts = call(first, "accounts.list", mapOf("connection_token" to token)).getJSONArray("accounts")
                assertEquals(1, accounts.length())
                assertEquals(SyntheticMailBackend.ACCOUNT_ID, accounts.getJSONObject(0).getString("account_id"))
                val beforeDeniedRead = app.backend.reads.get()
                assertEquals("denied", call(first, "folders.list", mapOf(
                    "connection_token" to token, "account_id" to SyntheticMailBackend.OTHER_ACCOUNT_ID,
                )).getString("error"))
                assertEquals(beforeDeniedRead, app.backend.reads.get())
                val content = call(first, "messages.read", keyArguments(token))
                assertEquals(SyntheticMailBackend.BODY, content.getString("body"))
                assertTrue(content.getBoolean("download_complete"))

                val clientId = "binder_" + UUID.randomUUID().toString()
                val send = keyArguments(token) + mapOf(
                    "operation_id" to clientId, "expected_version" to SyntheticMailBackend.VERSION,
                )
                assertEquals("denied", call(first, "drafts.send", send).getString("error"))
                assertEquals(0, app.backend.writes.get())
                var connection = engine.connectionsForLocalUi().single { it.id == connectionId }
                engine.updateConnectionLocally(connection.id, connection.revision, connection.label, policy(PermissionMode.ASK))
                assertEquals("pending", call(first, "drafts.send", send).getString("status"))
                assertEquals(0, app.backend.writes.get())
                val operation = engine.pendingOperationsForLocalUi().single { it.clientOperationId == clientId }
                val preview = app.runtime.loadPreview(operation)
                assertEquals(SyntheticMailBackend.FINGERPRINT, preview.fingerprint)
                assertEquals(listOf(SyntheticMailBackend.RECIPIENT.email), preview.to)
                engine.approveOperationLocally(operation.id, preview.fingerprint)
                app.runtime.enqueue(operation.id)
                val completed = withTimeout(10_000) {
                    var result = status(first, token, clientId)
                    while (result.getString("status") in setOf("pending", "ready", "started")) {
                        delay(100)
                        result = status(first, token, clientId)
                    }
                    result
                }
                assertEquals("succeeded", completed.getString("status"))
                assertEquals("queued", completed.getJSONObject("result").getString("status"))
                assertEquals("42", completed.getJSONObject("result").getString("outbox_message_id"))
                assertEquals(1, app.backend.writes.get())
                assertEquals("succeeded", call(first, "drafts.send", send).getString("status"))
                assertEquals(1, app.backend.writes.get())

                connection = engine.connectionsForLocalUi().single { it.id == connectionId }
                engine.updateConnectionLocally(connection.id, connection.revision, connection.label,
                    policy(PermissionMode.ASK, PermissionMode.ASK))
                val beforeAskRead = app.backend.reads.get()
                val missingReadId = call(first, "accounts.list", mapOf("connection_token" to token))
                assertEquals("operation_id_required", missingReadId.getString("error"))
                assertFalse(missingReadId.has("accounts"))
                val readId = "binder_read_" + UUID.randomUUID().toString()
                val pendingRead = call(first, "accounts.list", mapOf(
                    "connection_token" to token, "operation_id" to readId,
                ))
                assertEquals("pending", pendingRead.getString("status"))
                assertFalse(pendingRead.has("accounts"))
                assertFalse(pendingRead.has("result"))
                assertEquals(beforeAskRead, app.backend.reads.get())
                val readOperation = engine.pendingOperationsForLocalUi().single { it.clientOperationId == readId }
                val readReview = app.runtime.loadPreview(readOperation)
                engine.approveOperationLocally(readOperation.id, readReview.fingerprint)
                app.runtime.enqueue(readOperation.id)
                val approvedRead = withTimeout(10_000) {
                    var result = status(first, token, readId)
                    while (result.getString("status") in setOf("pending", "ready", "started")) {
                        delay(100)
                        result = status(first, token, readId)
                    }
                    result
                }
                assertEquals("succeeded", approvedRead.getString("status"))
                val scopedAccounts = approvedRead.getJSONObject("result").getJSONArray("accounts")
                assertEquals(1, scopedAccounts.length())
                assertEquals(SyntheticMailBackend.ACCOUNT_ID, scopedAccounts.getJSONObject(0).getString("account_id"))
                connection = engine.connectionsForLocalUi().single { it.id == connectionId }
                engine.updateConnectionLocally(connection.id, connection.revision, connection.label, policy(PermissionMode.ASK))
                val supersededRead = status(first, token, readId)
                assertFalse(supersededRead.has("result"))
                assertEquals("policy_changed", supersededRead.getString("error"))

                val unknown = rpc(first, "unknown.method", emptyMap())
                assertEquals(-32601, unknown.getJSONObject("error").getInt("code"))

                // The production service must answer its deadline; no real IO or mail is involved.
                val readsBeforeDeadline = app.backend.reads.get()
                app.backend.delayAccounts = true
                try {
                    val startedAt = SystemClock.elapsedRealtime()
                    val deadline = call(first, "accounts.list", mapOf("connection_token" to token))
                    val elapsed = SystemClock.elapsedRealtime() - startedAt
                    assertEquals(readsBeforeDeadline + 1, app.backend.reads.get())
                    assertTrue("The real service deadline must elapse", elapsed >= 4_000)
                    assertEquals("outcome_unknown", deadline.getString("error"))
                } finally {
                    app.backend.delayAccounts = false
                }
                connection = engine.connectionsForLocalUi().single { it.id == connectionId }
                engine.revokeConnectionLocally(connection.id, connection.revision)
                assertEquals("denied", call(first, "accounts.list", mapOf("connection_token" to token)).getString("error"))
                assertEquals(1, app.backend.writes.get())
            }
        }
    }

    private fun approveSyntheticBroker(app: McpFixtureApplication, uid: Int) {
        val resolved = AndroidCallerIdentityResolver(app).resolve(uid) ?: error("Fixture broker identity unavailable")
        val caller = CallerIdentity(resolved.uid, resolved.packageName, resolved.firstInstallTime, resolved.signerHashes)
        val ticket = app.runtime.brokers.pendingForLocalUi().single { it.caller == caller }
        app.runtime.brokers.approve(ticket.nonce)
    }

    private fun policy(send: PermissionMode, read: PermissionMode = PermissionMode.ALLOW) = ConnectionPolicy(
        setOf(SyntheticMailBackend.ACCOUNT_ID),
        Capability.entries.associateWith {
            when (it) {
                Capability.READ -> read
                Capability.SEND -> send
                else -> PermissionMode.DENY
            }
        },
    )

    private fun keyArguments(token: String): Map<String, Any?> = mapOf(
        "connection_token" to token, "account_id" to SyntheticMailBackend.ACCOUNT_ID,
        "folder_id" to "1", "message_id" to "1",
    )

    private fun status(broker: Broker, token: String, clientId: String): JSONObject =
        call(broker, "operations.status", mapOf("connection_token" to token, "operation_id" to clientId))

    private fun call(broker: Broker, name: String, arguments: Map<String, Any?>): JSONObject =
        rpc(broker, "tools/call", mapOf("name" to name, "arguments" to arguments))
            .getJSONObject("result").getJSONObject("structuredContent")

    private fun rpc(broker: Broker, method: String, params: Map<String, Any?>): JSONObject {
        val id = "fixture_" + sequence.incrementAndGet()
        val meta = mapOf(
            "io.modelcontextprotocol/protocolVersion" to McpWire.VERSION,
            "io.modelcontextprotocol/clientCapabilities" to emptyMap<String, Any?>(),
        )
        val request = McpJson.encode(mapOf(
            "jsonrpc" to "2.0", "id" to id, "method" to method, "params" to (params + ("_meta" to meta)),
        ))
        val response = broker.invoke(2, request)
        assertEquals(McpWire.OK, response.getInt("status"))
        val message = response.getString("message")
        assertTrue(message.toByteArray(Charsets.UTF_8).size <= 12 * 1024)
        return JSONObject(message).also { assertEquals(id, it.getString("id")) }
    }

    private class Broker(private val context: Context, packageName: String) : AutoCloseable {
        private val result = AtomicReference<ITestBroker>()
        private val ready = CountDownLatch(1)
        private val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                result.set(ITestBroker.Stub.asInterface(service))
                ready.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) { result.set(null) }
        }
        init {
            check(context.bindService(
                Intent().setComponent(ComponentName(packageName, BROKER_CLASS)), connection, Context.BIND_AUTO_CREATE,
            ))
            try {
                check(ready.await(3, TimeUnit.SECONDS))
            } catch (failure: Throwable) {
                runCatching { context.unbindService(connection) }
                throw failure
            }
        }
        fun invoke(operation: Int, message: String? = null): JSONObject {
            val value = JSONObject(checkNotNull(result.get()).invoke(operation, message))
            check(!value.has("fixture_error")) { "Isolated broker failed" }
            return value
        }
        override fun close() { context.unbindService(connection) }
    }

    companion object {
        private const val BROKER_A = "app.smallthings.email.mcp.broker"
        private const val BROKER_B = "app.smallthings.email.mcp.broker.other"
        private const val BROKER_CLASS = "app.smallthings.email.mcp.broker.TestBrokerService"
    }
}
