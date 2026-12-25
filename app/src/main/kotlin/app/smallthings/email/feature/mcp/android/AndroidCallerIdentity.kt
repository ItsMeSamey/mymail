package app.smallthings.email.feature.mcp.android

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Process
import android.os.UserManager
import app.smallthings.email.feature.mcp.policy.McpPolicyException
import app.smallthings.email.feature.mcp.policy.PolicyError
import app.smallthings.email.feature.mcp.protocol.McpProtocolException
import app.smallthings.email.feature.mcp.protocol.McpWire
import app.smallthingz.mcp.android.v1.IAndroidMcpCallback
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import org.koin.mp.KoinPlatform

internal data class AndroidCallerIdentity(
    val uid: Int,
    val packageName: String,
    val firstInstallTime: Long,
    val signerHashes: List<String>,
    val label: String,
) {
    val key: String get() = "$uid:$packageName:$firstInstallTime:${signerHashes.joinToString("+")}"
}

/** Never derives authority from a request label, package argument, or MCP metadata. */
internal class AndroidCallerIdentityResolver(context: Context) {
    private val context = context.applicationContext
    private val packages = this.context.packageManager
    private val users = this.context.getSystemService(UserManager::class.java)

    @Suppress("DEPRECATION")
    fun resolve(uid: Int): AndroidCallerIdentity? {
        if (users?.isUserUnlocked != true || uid == Process.myUid()) return null
        val packageName = packages.getPackagesForUid(uid)?.singleOrNull() ?: return null
        return try {
            val info = packages.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val application = info.applicationInfo ?: return null
            if (application.uid != uid || info.sharedUserId != null || !application.enabled) return null
            val signers = info.signingInfo?.apkContentsSigners?.takeIf { it.isNotEmpty() } ?: return null
            val hashes = signers.map { signer ->
                MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()).joinToString("") { "%02x".format(it) }
            }.sorted()
            AndroidCallerIdentity(uid, packageName, info.firstInstallTime, hashes, packages.getApplicationLabel(application).toString())
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    fun isCurrent(identity: AndroidCallerIdentity): Boolean = resolve(identity.uid)?.key == identity.key
}

internal interface McpEndpoint {
    suspend fun hasAccess(caller: AndroidCallerIdentity): Boolean
    suspend fun requestConsent(caller: AndroidCallerIdentity): PendingIntent?
    suspend fun accessState(caller: AndroidCallerIdentity, revokeThrough: Long? = null): String
    suspend fun rpc(caller: AndroidCallerIdentity, message: String): String
    suspend fun runOperation(operationId: String)
}

/** Only transport/bootstrap is exported. Every email call requires a separate scoped connection. */
class McpProviderService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slots = Semaphore(8)
    private val deadlines = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "email-mcp-replies").apply { isDaemon = true }
    }
    private val resolver by lazy { AndroidCallerIdentityResolver(applicationContext) }

    private data class Reply(val status: Int, val message: String? = null, val consent: PendingIntent? = null)

    private val provider = object : IAndroidMcpProvider.Stub() {
        override fun getAccess(callback: IAndroidMcpCallback?) {
            dispatch(callback, { Reply(McpWire.UNAVAILABLE) }) { endpoint, caller ->
                Reply(if (endpoint.hasAccess(caller)) McpWire.OK else McpWire.CONSENT_REQUIRED)
            }
        }

        override fun requestConsent(callback: IAndroidMcpCallback?) {
            dispatch(callback, { Reply(McpWire.UNAVAILABLE) }) { endpoint, caller ->
                endpoint.requestConsent(caller)?.let { Reply(McpWire.OK, consent = it) } ?: Reply(McpWire.DENIED)
            }
        }

        override fun getAccessState(callback: IAndroidMcpCallback?) {
            replyWithAccessState(callback, null)
        }

        override fun revokeAccess(throughRevision: String?, callback: IAndroidMcpCallback?) {
            val cutoff = throughRevision?.takeIf { it.length in 1..19 }?.toLongOrNull()
            if (cutoff == null || cutoff < 0 || cutoff.toString() != throughRevision) {
                runCatching { callback?.complete(McpWire.DENIED, null, null) }
                return
            }
            replyWithAccessState(callback, cutoff)
        }

        override fun rpc(message: String?, callback: IAndroidMcpCallback?) {
            if (message == null) {
                runCatching { callback?.complete(McpWire.DENIED, null, null) }
                return
            }
            dispatch(callback, { unknownReply(message) }) { endpoint, caller ->
                if (!endpoint.hasAccess(caller)) Reply(McpWire.DENIED)
                else Reply(McpWire.OK, message = endpoint.rpc(caller, message))
            }
        }
    }

    private fun replyWithAccessState(callback: IAndroidMcpCallback?, cutoff: Long?) {
        dispatch(callback, { Reply(McpWire.UNAVAILABLE) }) { endpoint, caller ->
            try {
                Reply(McpWire.OK, endpoint.accessState(caller, cutoff))
            } catch (failure: McpPolicyException) {
                Reply(if (failure.code == PolicyError.DENIED) McpWire.DENIED else McpWire.UNAVAILABLE)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? =
        provider.takeIf { intent?.action == McpWire.DISCOVERY_ACTION }

    private fun dispatch(
        callback: IAndroidMcpCallback?,
        incomplete: () -> Reply,
        work: suspend (McpEndpoint, AndroidCallerIdentity) -> Reply,
    ) {
        if (callback == null) return
        val uid = Binder.getCallingUid() // Capture on this Binder thread, before any dispatcher hop.
        if (!slots.tryAcquire()) {
            runCatching { callback.complete(McpWire.UNAVAILABLE, null, null) }
            return
        }
        val replied = AtomicBoolean()
        fun reply(value: Reply) {
            if (replied.compareAndSet(false, true)) {
                runCatching { callback.complete(value.status, value.message, value.consent) }
            }
        }
        val deadline = try {
            deadlines.schedule({ reply(incomplete()) }, 4_500, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            slots.release()
            reply(Reply(McpWire.UNAVAILABLE))
            return
        }
        scope.launch {
            try {
                val caller = resolver.resolve(uid)
                if (caller == null) reply(Reply(McpWire.DENIED))
                else reply(work(KoinPlatform.getKoin().get(), caller))
            } catch (_: Exception) {
                // A mutating call may already have committed. Do not report it as safely unexecuted.
                reply(incomplete())
            }
        }.invokeOnCompletion { failure ->
            deadline.cancel(false)
            slots.release()
            if (failure != null) reply(incomplete())
        }
    }

    private fun unknownReply(message: String): Reply {
        val request = try { McpWire.parse(message) } catch (failure: McpProtocolException) {
            return Reply(McpWire.OK, McpWire.error(failure.requestId, failure.code, failure.publicMessage))
        } catch (_: Exception) {
            return Reply(McpWire.OK, McpWire.error(null, -32700, "Invalid JSON"))
        }
        if (request.method != "tools/call") {
            return Reply(McpWire.OK, McpWire.error(request.id, -32000, "Provider request timed out"))
        }
        val arguments = request.params["arguments"] as? Map<*, *>
        val operationId = (arguments?.get("operation_id") as? String)
            ?.takeIf { Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}").matches(it) }
        val value = linkedMapOf<String, Any?>("error" to "outcome_unknown")
        if (operationId != null) value["operation_id"] = operationId
        return Reply(McpWire.OK, McpWire.response(request.id, McpWire.toolResult(
            "Request outcome is not yet known. Check the same operation before retrying.",
            value, isError = true,
        )))
    }

    override fun onDestroy() {
        scope.cancel()
        deadlines.shutdownNow()
        super.onDestroy()
    }
}
