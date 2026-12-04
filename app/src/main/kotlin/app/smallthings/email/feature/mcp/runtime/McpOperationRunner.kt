package app.smallthings.email.feature.mcp.runtime

import app.smallthings.email.feature.mcp.api.McpAppNavigationException
import app.smallthings.email.feature.mcp.backend.*
import app.smallthings.email.feature.mcp.policy.*
import app.smallthings.email.feature.mcp.protocol.McpJson
import app.smallthings.email.feature.mcp.tools.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Executes persisted authority once; receives the same semaphore as foreground MIME preparation. */
internal class McpOperationRunner(
    private val engine: McpPolicyEngine,
    private val backend: MailBackend,
    private val executor: MailToolExecutor,
    private val mailSlots: Semaphore,
    private val appTools: McpApplicationTools? = null,
    private val notifyLocalChange: suspend () -> Unit = {},
) {
    suspend fun run(operationId: String) {
        var permit: DispatchPermit? = null
        try {
            mailSlots.withPermit {
                val record = engine.operationForLocalUi(operationId)
                if (record.state != OperationState.READY) return@withPermit
                val admitted = engine.startOperation(record.id, record.fingerprint)
                permit = admitted
                // Invalid persisted commands fail before admission to any backend side effect.
                val command = restore(record)
                val access = admitted.policy.mailAccess()
                val result = if (command is MailCommand.Application) {
                    runApplication(command, admitted, record)
                } else if (command is MailCommand.Mutate) {
                    val prepared = executor.prepare(command, access)
                    backend.execute(access, prepared, MailCommitGate { fingerprint, write ->
                        engine.withCommitPermit(admitted, fingerprint, write)
                    }).let(executor::mutationReceipt)
                } else {
                    val (result, fingerprint) = executor.readForDisclosure(command, access)
                    engine.withCommitPermit(admitted, fingerprint) { Unit }
                    result
                }
                // execute returns only after the enclosing SQLite transaction commits.
                engine.completeOperation(admitted, McpJson.encode(result))
                permit = null
            }
        } catch (failure: Exception) {
            withContext(NonCancellable) {
                permit?.let { admitted ->
                    runCatching {
                        val record = engine.operationForLocalUi(admitted.operationId)
                        if (record.state == OperationState.STARTED) {
                            if (record.commitAttempted) engine.markUnknown(admitted)
                            else engine.failBeforeCommit(admitted, safeFailure(failure))
                        }
                    }
                }
            }
            if (failure is CancellationException) throw failure
        } finally {
            withContext(NonCancellable) { runCatching { notifyLocalChange() } }
        }
    }


    private suspend fun runApplication(command: MailCommand.Application, permit: DispatchPermit, record: OperationRecord): Map<String, Any?> {
        val tools = appTools ?: throw MailBackendException("feature_unavailable")
        val navigation = tools.prepareNavigation(command)
        val fingerprint = tools.fingerprint(command, navigation)
        val action = command.action
        if (action is MailCommand.AppAction.Held) {
            val folders = tools.heldFolders ?: throw MailBackendException("feature_unavailable")
            val reviewer = "mcp/${record.connectionId}/${record.connectionRevision}/${record.globalRevision}"
            return folders.execute(requireNotNull(command.accountId), action, reviewer) { write ->
                engine.withCommitPermit(permit, fingerprint, write)
            }
        }
        if (navigation == null) {
            return tools.write(command) { action ->
                if (command.changesGlobalMailCacheTarget()) engine.withGlobalStorageTargetPermit(permit, fingerprint, action)
                else engine.withCommitPermit(permit, fingerprint, action)
            }
        }
        val guard = engine.prepareNavigationDispatch(permit, fingerprint)
        var enteredDispatch = false
        val delivery = try {
            navigation.launch { launch ->
                guard {
                    enteredDispatch = true
                    launch()
                }
            }
        } catch (failure: Exception) {
            if (!enteredDispatch || failure is McpAppNavigationException) {
                engine.failUndeliveredNavigation(permit, safeFailure(failure))
            }
            throw failure
        }
        if (!enteredDispatch) {
            engine.failUndeliveredNavigation(permit, "navigation_unavailable")
            throw MailBackendException("navigation_unavailable")
        }
        return when (action) {
            is MailCommand.AppAction.Open -> mapOf("screen" to action.screen, "delivery" to delivery)
            is MailCommand.AppAction.SetReaderFormat -> mapOf("format" to action.format.wireName, "delivery" to delivery)
            else -> error("Unexpected foreground action")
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


    private fun safeFailure(failure: Exception): String = when (failure) {
        is McpPolicyException -> failure.code.name.lowercase()
        is McpAppNavigationException -> failure.code
        is MailBackendException -> failure.code
        is McpToolInputException -> failure.code
        is CancellationException -> "cancelled"
        else -> "provider_unavailable"
    }
}
