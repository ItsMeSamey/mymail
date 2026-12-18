package app.smallthings.email.feature.mcp.runtime

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.text.BidiFormatter
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import app.smallthings.email.android.R
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.mcp.android.AndroidCallerIdentity
import app.smallthings.email.feature.mcp.android.AndroidCallerIdentityResolver
import app.smallthings.email.feature.mcp.android.McpEndpoint
import app.smallthings.email.feature.mcp.api.McpAccountRemoval
import app.smallthings.email.feature.mcp.backend.MailAccess
import app.smallthings.email.feature.mcp.backend.MailAccount
import app.smallthings.email.feature.mcp.backend.MailBackend
import app.smallthings.email.feature.mcp.backend.MailBackendException
import app.smallthings.email.feature.mcp.backend.MailMutation
import app.smallthings.email.feature.mcp.policy.CallerIdentity
import app.smallthings.email.feature.mcp.policy.Capability
import app.smallthings.email.feature.mcp.policy.ConnectionPolicy
import app.smallthings.email.feature.mcp.policy.ConnectionRequestState
import app.smallthings.email.feature.mcp.policy.McpPolicyEngine
import app.smallthings.email.feature.mcp.policy.McpPolicyException
import app.smallthings.email.feature.mcp.policy.OperationRecord
import app.smallthings.email.feature.mcp.policy.OperationSpec
import app.smallthings.email.feature.mcp.policy.OperationState
import app.smallthings.email.feature.mcp.policy.OperationView
import app.smallthings.email.feature.mcp.policy.PermissionMode
import app.smallthings.email.feature.mcp.policy.PolicyError
import app.smallthings.email.feature.mcp.protocol.McpJson
import app.smallthings.email.feature.mcp.protocol.McpProtocolException
import app.smallthings.email.feature.mcp.protocol.McpRequest
import app.smallthings.email.feature.mcp.protocol.McpWire
import app.smallthings.email.feature.mcp.storage.AtomicPolicyRepository
import app.smallthings.email.feature.mcp.storage.BrokerAccessStore
import app.smallthings.email.feature.mcp.tools.MailCommand
import app.smallthings.email.feature.mcp.tools.changesGlobalMailCacheTarget
import app.smallthings.email.feature.mcp.tools.McpCommand
import app.smallthings.email.feature.mcp.tools.McpToolCatalog
import app.smallthings.email.feature.mcp.tools.McpToolCodec
import app.smallthings.email.feature.mcp.tools.McpToolInputException
import app.smallthings.email.feature.mcp.ui.McpConsentActivity
import app.smallthings.email.feature.mcp.ui.McpLocalPreview
import app.smallthings.email.feature.mcp.ui.McpLocalServices
import app.smallthings.email.feature.mcp.storage.legacyAwareHistory
import app.smallthings.email.feature.mcp.storage.retireBrokerSessions
import app.smallthings.email.feature.mcp.ui.McpUiOperationKind
import app.smallthings.email.legacy.ui.settings.general.StorageOverview
import app.smallthings.email.legacy.ui.settings.general.StorageUsageReader
import java.util.Locale
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/** Single process authority. Mail content is data; no text from mail is interpreted as a command. */
internal class McpRuntime(
    context: Context,
    private val backend: MailBackend,
    private val accounts: LegacyAccountManager,
    private val appTools: McpApplicationTools? = null,
    private val connectedAccountIds: () -> Set<String> = {
        accounts.findAll().filter { it.isFinishedSetup }.map { it.id.toString() }.toSet()
    },
    storageUsage: StorageUsageReader? = null,
    private val appStorageOverview: (suspend (Set<String>) -> StorageOverview)? = null,
    private val notifyLocalChange: suspend () -> Unit = {},
) : McpEndpoint, McpLocalServices, McpAccountRemoval {
    private val context = context.applicationContext
    private val resolver = AndroidCallerIdentityResolver(this.context)
    override val brokers = BrokerAccessStore(this.context)
    private val initialize = Mutex()
    private val recovery = Mutex()
    @Volatile private var nextRecoveryAt = 0L
    private val mailSlots = Semaphore(1)
    private val executor = MailToolExecutor(backend, storage = storageUsage)
    @Volatile private var policy: McpPolicyEngine? = null
    private val uiChanges = Channel<Unit>(Channel.CONFLATED)
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        uiScope.launch {
            for (change in uiChanges) {
                try { notifyLocalChange() } catch (failure: CancellationException) {
                    throw failure
                } catch (_: Exception) {
                    // A local screen refresh cannot consume or lose a one-time connection claim.
                }
            }
        }
    }

    private fun publishUiChange() { uiChanges.trySend(Unit) }

    private suspend fun policyEngine(): McpPolicyEngine = policy ?: initialize.withLock {
        policy ?: McpPolicyEngine(
            AtomicPolicyRepository(context),
            ::principalCurrent,
            isAccountAvailable = ::isAccountAvailable,
            connectedAccountIds = connectedAccountIds,
            hasCachedBrokerGrant = brokers::hasCachedGrant,
            hasFullBrokerApproval = brokers::hasFullAccess,
        ).also { policy = it }
    }

    override suspend fun engine(): McpPolicyEngine = withContext(Dispatchers.IO) {
        val current = policyEngine()
        current.refreshConnectedAccounts()
        reconcileReady(current)
        current
    }

    override fun remove(accountId: String, removeAccount: () -> Unit) {
        val engine = runBlocking { engine() }
        try {
            engine.withAccountRetirement(accountId, removeAccount)
        } finally {
            publishUiChange()
        }
    }

    private fun isAccountAvailable(accountId: String): Boolean {
        return accounts.findAll().any { it.id.toString() == accountId && it.isFinishedSetup }
    }

    private fun reconcileReady(engine: McpPolicyEngine) {
        val now = SystemClock.elapsedRealtime()
        if (now < nextRecoveryAt || !recovery.tryLock()) return
        try {
            if (now < nextRecoveryAt) return
            nextRecoveryAt = now + 5_000
            // Covers the journal-to-WorkManager crash gap and a failed enqueue in this process.
            engine.readyOperationsForLocalWorker(64).forEach { record -> runCatching { schedule(record.id) } }
        } finally {
            recovery.unlock()
        }
    }

    private fun AndroidCallerIdentity.principal() = CallerIdentity(
        uid, packageName, firstInstallTime, signerHashes,
    )

    override fun resolveCaller(caller: CallerIdentity): AndroidCallerIdentity? =
        resolver.resolve(caller.uid)?.takeIf { it.principal() == caller }

    private fun principalCurrent(caller: CallerIdentity): Boolean =
        resolveCaller(caller) != null && brokers.allowed(caller)

    override suspend fun accessState(caller: AndroidCallerIdentity, revokeThrough: Long?): String = withContext(Dispatchers.IO) {
        if (!resolver.isCurrent(caller)) throw McpPolicyException(PolicyError.DENIED)
        val who = caller.principal()
        val engine = policyEngine()
        engine.withBrokerRevocation {
            if (!resolver.isCurrent(caller)) throw McpPolicyException(PolicyError.DENIED)
            val previous = engine.legacyAwareHistory(brokers, who)
            val state = if (revokeThrough == null) previous else brokers.revokeThrough(who, revokeThrough)
            if (state.cleanupPendingFor != 0L) {
                engine.retireBrokerSessions(brokers, who)
            }
            if (state != previous || state.cleanupPendingFor != 0L) publishUiChange()
            val granted = state.approved != 0L && engine.hasSessionApproval(who)
            McpJson.encode(mapOf(
                "revision" to state.issued.toString(),
                "revoked_through" to state.revokedThrough.toString(),
                "granted" to granted,
            ))
        }
    }

    override suspend fun hasAccess(caller: AndroidCallerIdentity): Boolean = withContext(Dispatchers.IO) {
        if (!resolver.isCurrent(caller)) return@withContext false
        if (hasDurableMailApproval(caller.principal())) return@withContext true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            // Older Control clients send the user to Agent access without requesting a PendingIntent.
            if (brokers.observe(caller.principal())) publishUiChange()
        }
        false
    }

    override suspend fun requestConsent(caller: AndroidCallerIdentity): PendingIntent? = withContext(Dispatchers.IO) {
        if (!resolver.isCurrent(caller) || hasDurableMailApproval(caller.principal())) return@withContext null
        val ticket = brokers.issueConsent(caller.principal(), caller.label)
        val intent = Intent(context, McpConsentActivity::class.java)
            .setData(Uri.Builder().scheme("email-mcp-consent").authority(context.packageName).appendPath(ticket.nonce).build())
            .putExtra("app.smallthings.email.feature.mcp.BROKER_NONCE", ticket.nonce)
        val pending = PendingIntent.getActivity(
            context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
        )
        publishUiChange()
        pending
    }

    private suspend fun hasDurableMailApproval(caller: CallerIdentity): Boolean =
        brokers.hasFullAccess(caller) ||
            (brokers.allowed(caller) && engine().hasSessionApproval(caller))

    override suspend fun localAccounts(): List<MailAccount> = withContext(Dispatchers.IO) {
        mailSlots.withPermit {
            backend.listAccounts(MailAccess(accounts.findAll().map { it.id.toString() }.toSet()))
        }
    }

    override suspend fun rpc(caller: AndroidCallerIdentity, message: String): String = withContext(Dispatchers.IO) {
        val request = try { McpWire.parse(message) } catch (failure: McpProtocolException) {
            return@withContext McpWire.error(failure.requestId, failure.code, failure.publicMessage)
        }
        try {
            if (!principalCurrent(caller.principal())) throw McpPolicyException(PolicyError.DENIED)
            val engine = engine()
            when (request.method) {
                "server/discover" -> McpWire.response(request.id, McpWire.discover(versionName()))
                "tools/list" -> catalog(request, engine.policiesForCaller(caller.principal()))
                "tools/call" -> {
                    val command = McpToolCodec.parse(
                        request.params.getValue("name") as String,
                        request.params["arguments"]?.let(McpWire::objectValue) ?: emptyMap(),
                    )
                    val result = call(caller.principal(), command, engine)
                    McpWire.response(request.id, McpWire.toolResult("Email", result))
                }
                else -> McpWire.error(request.id, -32601, "Method not found")
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: McpProtocolException) {
            McpWire.error(request.id, failure.code, failure.publicMessage)
        } catch (failure: McpPolicyException) {
            toolError(request.id, failure.code.name.lowercase())
        } catch (failure: McpToolInputException) {
            toolError(request.id, failure.code)
        } catch (failure: MailBackendException) {
            toolError(request.id, failure.code)
        } catch (_: Exception) {
            // Durable admission may already exist. The stable client operation key remains authoritative.
            toolError(request.id, if (request.method == "tools/call") "outcome_unknown" else "provider_unavailable")
        }
    }

    private suspend fun call(caller: CallerIdentity, command: McpCommand, engine: McpPolicyEngine): Map<String, Any?> =
        when (command) {
            is McpCommand.RequestConnection -> {
                val ticket = engine.requestConnection(caller, command.label)
                publishUiChange()
                mapOf("status" to (if (ticket.approved) "approved" else "pending"),
                    "request_id" to ticket.requestId, "proof" to ticket.proof)
            }
            is McpCommand.ClaimConnection -> {
                if (!engine.usesBrokerSessionApproval &&
                    engine.connectionRequestStatus(caller, command.requestId, command.proof) == ConnectionRequestState.PENDING
                ) {
                    mapOf("status" to "pending", "request_id" to command.requestId)
                } else {
                    val connection = engine.claimConnection(caller, command.requestId, command.proof)
                    publishUiChange()
                    mapOf("status" to "connected", "connection_id" to connection.connectionId, "connection_token" to connection.token)
                }
            }
            is McpCommand.OperationStatus -> {
                val operation = engine.operationStatusByClientId(caller, command.connectionToken, command.operationId)
                if (operation == null) mapOf("status" to "not_found", "operation_id" to command.operationId)
                else {
                    if (operation.state == OperationState.READY) enqueue(operation.id)
                    operationResult(operation, command.operationId)
                }
            }
            is MailCommand -> mail(caller, command, engine)
        }

    private suspend fun mail(caller: CallerIdentity, command: MailCommand, engine: McpPolicyEngine): Map<String, Any?> {
        val token = command.connectionToken ?: throw McpPolicyException(PolicyError.DENIED)
        command.operationId?.let { id ->
            engine.findOperation(caller, token, id, command.canonicalCommand)?.let { existing ->
                if (existing.state == OperationState.READY) enqueue(existing.id)
                return operationResult(existing, id)
            }
        }
        val grant = engine.authorizePrepare(caller, token, command.capability, command.accountIds)
        if (command is MailCommand.Application && command.changesGlobalMailCacheTarget()) {
            engine.requireGlobalStorageTargetAccess(grant)
        }
        if (command is MailCommand.StorageUsage && command.appView) {
            fun verifyRoster() {
                val roster = accounts.findAll()
                if (grant.allowedAccountIds.isEmpty() || roster.any { !it.isFinishedSetup } ||
                    roster.map { it.id.toString() }.toSet() != grant.allowedAccountIds) {
                    throw McpPolicyException(PolicyError.DENIED)
                }
            }
            engine.withWholeAppStorageReadPermit(grant) { verifyRoster() }
            val measure = appStorageOverview ?: throw MailBackendException("feature_unavailable")
            if (!mailSlots.tryAcquire()) throw MailBackendException("storage_busy")
            val report = try {
                withTimeoutOrNull(3_000L) { measure(grant.allowedAccountIds) } ?: throw MailBackendException("storage_timeout")
            } finally { mailSlots.release() }
            return engine.withWholeAppStorageReadPermit(grant) {
                verifyRoster()
                mapOf("total_bytes" to report.totalBytes, "estimated" to report.estimated, "app_bytes" to report.appBytes,
                    "data_bytes" to report.dataBytes, "cache_bytes" to report.cacheBytes, "breakdown_matches_total" to report.breakdownMatchesTotal,
                    "install_volume" to report.installVolume?.let {
                        mapOf("total_bytes" to report.installVolumeTotalBytes, "app_bytes" to it.code, "data_bytes" to it.data, "cache_bytes" to it.cache)
                    },
                    "categories" to report.categories.mapKeys { it.key.name.lowercase(Locale.ROOT) })
            }
        }
        val mode = engine.preparationMode(grant)
        val access = grant.policy.mailAccess(
            includeSharedCache = command is MailCommand.StorageUsage && mode == PermissionMode.ALLOW &&
                engine.hasFullStorageAccess(grant),
        )
        if (command.capability == Capability.READ && mode == PermissionMode.ALLOW) {
            val result = if (command is MailCommand.Application) {
                applicationTools().read(command)
            } else if (command is MailCommand.StorageUsage) {
                if (!mailSlots.tryAcquire()) throw MailBackendException("storage_busy")
                try { executor.read(command, access) } finally { mailSlots.release() }
            } else mailSlots.withPermit { executor.read(command, access) }
            return engine.withReadPermit(grant) { result }
        }
        val operationId = command.operationId ?: throw McpToolInputException("operation_id_required")
        val fingerprint = if (command is MailCommand.Application) {
            applicationTools().let { it.fingerprint(command, it.prepareNavigation(command)) }
        } else if (command is MailCommand.Mutate) {
            mailSlots.withPermit { executor.prepare(command, access).fingerprint }
        } else mailSlots.withPermit { executor.readFingerprint(command, grant.allowedAccountIds) }
        val operation = engine.submit(
            grant, operationId, OperationSpec(command.canonicalCommand, fingerprint, if (command is MailCommand.Application) "application" else operationKind(command).name.lowercase()),
        )
        if (operation.state == OperationState.READY) enqueue(operation.id)
        publishUiChange()
        return operationResult(operation, operationId)
    }

    private fun applicationTools() = appTools ?: throw MailBackendException("feature_unavailable")

    override suspend fun enqueue(operationId: String) = withContext(Dispatchers.IO) {
        schedule(operationId).result.get()
        Unit
    }

    private fun schedule(operationId: String) = WorkManager.getInstance(context).enqueueUniqueWork(
        "email-mcp-" + operationId, ExistingWorkPolicy.KEEP,
        OneTimeWorkRequestBuilder<McpOperationWorker>()
            .setInputData(workDataOf(McpOperationWorker.OPERATION_ID to operationId)).build(),
    )

    override suspend fun runOperation(operationId: String) = withContext(Dispatchers.IO) {
        McpOperationRunner(engine(), backend, executor, mailSlots, appTools) { publishUiChange() }.run(operationId)
    }

    override fun operationKind(record: OperationRecord): McpUiOperationKind = operationKind(restore(record))

    private fun operationKind(command: MailCommand): McpUiOperationKind = when (command) {
        is MailCommand.Mutate -> when (val mutation = command.mutation) {
            is MailMutation.CreateFromMessage -> McpUiOperationKind.CREATE_DRAFT
            is MailMutation.SaveDraft -> if (mutation.existing == null) McpUiOperationKind.CREATE_DRAFT else McpUiOperationKind.UPDATE_DRAFT
            is MailMutation.SendDraft -> McpUiOperationKind.SEND
            is MailMutation.EditDraftAttachment -> McpUiOperationKind.UPDATE_DRAFT
            is MailMutation.SetFlag -> McpUiOperationKind.EDIT_MESSAGES
            is MailMutation.Move, is MailMutation.Spam -> McpUiOperationKind.MOVE
            is MailMutation.SetFolderSetting -> McpUiOperationKind.EDIT_FOLDER_SETTINGS
            is MailMutation.SyncAccount -> McpUiOperationKind.SYNC_ACCOUNT
            is MailMutation.CreateFolder -> McpUiOperationKind.CREATE_FOLDER
            is MailMutation.Copy, is MailMutation.ControllerRequest -> McpUiOperationKind.EDIT_MESSAGES
            is MailMutation.Archive -> McpUiOperationKind.ARCHIVE
            is MailMutation.Trash -> McpUiOperationKind.TRASH
            is MailMutation.PermanentDelete -> McpUiOperationKind.PERMANENT_DELETE
        }
        else -> McpUiOperationKind.READ
    }

    override suspend fun loadPreview(record: OperationRecord): McpLocalPreview = withContext(Dispatchers.IO) {
        val engine = engine()
        val live = engine.operationForLocalUi(record.id)
        if (live != record || live.state != OperationState.PENDING) throw McpPolicyException(PolicyError.CONFLICT)
        val connection = engine.connectionsForLocalUi().singleOrNull { it.id == live.connectionId }
            ?: throw McpPolicyException(PolicyError.DENIED)
        if (connection.revoked || connection.revision != live.connectionRevision || !principalCurrent(live.caller)) {
            throw McpPolicyException(PolicyError.DENIED)
        }
        val command = restore(live)
        mailSlots.withPermit {
            val prepared = if (command is MailCommand.Mutate) executor.prepare(command, connection.policy.mailAccess()) else null
            executor.localPreview(command, prepared, connection.policy.accountIds) { source, destination ->
                val bidi = BidiFormatter.getInstance(context.resources.configuration.locales[0])
                context.getString(R.string.mcp_folder_route, bidi.unicodeWrap(source), bidi.unicodeWrap(destination))
            }.also {
                if (it.fingerprint != live.fingerprint) throw McpPolicyException(PolicyError.CONFLICT)
            }
        }
    }

    private fun restore(record: OperationRecord): MailCommand {
        val canonical = record.canonicalCommand ?: throw McpPolicyException(PolicyError.CONFLICT)
        val command = McpToolCodec.restoreMail(canonical)
        if (command.capability != record.capability || command.accountIds != record.requestedAccountIds) {
            throw McpPolicyException(PolicyError.DENIED)
        }
        return command
    }

    private fun operationResult(view: OperationView, clientId: String): Map<String, Any?> = buildMap {
        put("operation_id", clientId)
        put("status", view.state.name.lowercase())
        view.errorCode?.let { put("error", it) }
        view.resultJson?.let { put("result", McpJson.parseObject(it)) }
    }

    private fun catalog(request: McpRequest, policies: List<ConnectionPolicy>): String {
        val visible = McpToolCatalog.entries.filter { entry ->
            entry.bootstrap || entry.capability == null || policies.any { it.mode(entry.capability) != PermissionMode.DENY }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(visible.joinToString("|") { it.name }.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val cursor = request.params["cursor"] as? String
        val offset = if (cursor == null) 0 else {
            val parts = cursor.split(":")
            if (parts.size != 2 || parts[0] != digest) throw McpProtocolException(-32602, "Invalid cursor")
            parts[1].toIntOrNull()?.takeIf { it in 0..visible.size } ?: throw McpProtocolException(-32602, "Invalid cursor")
        }
        var end = offset
        var response: String? = null
        while (end < visible.size) {
            val next = end + 1
            val page = linkedMapOf<String, Any?>(
                "tools" to visible.subList(offset, next).map { it.asJson() }, "ttlMs" to 0, "cacheScope" to "private",
            )
            if (next < visible.size) page["nextCursor"] = "$digest:$next"
            val encoded = runCatching { McpWire.response(request.id, page) }.getOrNull() ?: break
            response = encoded
            end = next
        }
        return response ?: if (offset == visible.size) {
            McpWire.response(request.id, mapOf("tools" to emptyList<Any>(), "ttlMs" to 0, "cacheScope" to "private"))
        } else throw McpToolInputException("result_too_large")
    }

    @Suppress("DEPRECATION")
    private fun versionName(): String = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0.1.0"

    private fun toolError(id: String, code: String): String =
        McpWire.response(id, McpWire.toolResult("Request unavailable", mapOf("error" to code), isError = true))

}
