package app.smallthingz.bettermail.mcp

import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import app.smallthingz.mcp.android.v1.IAndroidMcpCallback
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore

/** Only transport/bootstrap is exported. Every email call requires a separate scoped connection. */
class McpProviderService : Service() {
    private val workers = Executors.newFixedThreadPool(4).asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + workers)
    private val slots = Semaphore(8)
    private val deadlines = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "email-mcp-replies").apply { isDaemon = true }
    }
    private val resolver by lazy { AndroidCallerIdentityResolver(applicationContext) }

    private data class Reply(val status: Int, val message: String? = null, val consent: PendingIntent? = null)

    private val provider = object : IAndroidMcpProvider.Stub() {
        override fun getAccess(callback: IAndroidMcpCallback?) {
            dispatch(callback, { Reply(McpWire.UNAVAILABLE) }) { caller ->
                Reply(if (approved(caller) != null) McpWire.OK else McpWire.CONSENT_REQUIRED)
            }
        }

        override fun requestConsent(callback: IAndroidMcpCallback?) {
            dispatch(callback, { Reply(McpWire.UNAVAILABLE) }) { caller ->
                Pairing.request(applicationContext, caller)?.let { Reply(McpWire.OK, consent = it) } ?: Reply(McpWire.DENIED)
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
            dispatch(callback, { unknownReply(message) }) { caller ->
                val grant = approved(caller) ?: return@dispatch Reply(McpWire.DENIED)
                if (!Pairing.current(applicationContext, grant)) return@dispatch Reply(McpWire.DENIED)
                val response = McpWire.handle(applicationContext, grant, message)
                if (Pairing.current(applicationContext, grant)) Reply(McpWire.OK, response) else Reply(McpWire.DENIED)
            }
        }
    }

    private fun approved(caller: AndroidCallerIdentity) = Pairing.grants(this).find { it.key == caller.key }

    private fun replyWithAccessState(callback: IAndroidMcpCallback?, cutoff: Long?) {
        dispatch(callback, { Reply(McpWire.UNAVAILABLE) }) { caller ->
            Pairing.state(this, caller, cutoff)?.let { Reply(McpWire.OK, it) } ?: Reply(McpWire.DENIED)
        }
    }

    override fun onBind(intent: Intent?): IBinder? =
        provider.takeIf { intent?.action == McpWire.DISCOVERY_ACTION }

    private fun dispatch(
        callback: IAndroidMcpCallback?,
        incomplete: () -> Reply,
        work: suspend (AndroidCallerIdentity) -> Reply,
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
                if (replied.get()) return@launch
                val caller = resolver.resolve(uid)
                if (caller == null) reply(Reply(McpWire.DENIED))
                else reply(work(caller))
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
        workers.close()
        deadlines.shutdownNow()
        super.onDestroy()
    }
}
