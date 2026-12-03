package app.smallthings.email.legacy.backend

import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.mail.ServerSettings
import java.util.concurrent.CopyOnWriteArraySet
import app.smallthings.email.backend.api.BackendFactory
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.LegacyAccountNotFoundException
import app.smallthings.email.core.android.account.requireAccount
import app.smallthings.email.feature.account.AccountId

class BackendManager(
    private val backendFactories: Map<String, BackendFactory>,
    private val accountManager: LegacyAccountManager,
) {
    private val backendCache = mutableMapOf<AccountId, BackendContainer>()
    private val listeners = CopyOnWriteArraySet<BackendChangedListener>()

    fun supportsScopedFolderDeletion(account: LegacyAccount): Boolean =
        backendFactories[account.incomingServerSettings.type] is SnapshotFolderDeleteFactory

    fun deleteAllMessages(account: LegacyAccount, folderServerId: String): Boolean {
        val factory = backendFactories[account.incomingServerSettings.type] as? SnapshotFolderDeleteFactory ?: return false
        factory.deleteAllMessages(account, folderServerId)
        return true
    }

    fun getBackend(accountId: AccountId): Backend = checkNotNull(getBackend(accountId, activeOnly = false))

    /** Select the backend with the same immutable settings that passed replay identity checks. */
    fun getReplayBackend(account: LegacyAccount): Backend =
        checkNotNull(getBackend(account.id, activeOnly = false, snapshot = account))

    // Pending removal hides the account before deleting its stores.
    fun getActiveBackendOrNull(accountId: AccountId): Backend? = getBackend(accountId, activeOnly = true)

    private fun getBackend(accountId: AccountId, activeOnly: Boolean, snapshot: LegacyAccount? = null): Backend? {
        val newBackend = synchronized(backendCache) {
            val container = backendCache[accountId]
            val account = snapshot ?: if (activeOnly) {
                accountManager.findById(accountId)?.takeIf { it.isFinishedSetup } ?: return null
            } else {
                accountManager.requireAccount(accountId)
            }
            if (container != null && isBackendStillValid(container, account)) {
                return container.backend
            }

            val backend = try {
                createBackend(account)
            } catch (e: LegacyAccountNotFoundException) {
                if (activeOnly && e.accountId == accountId) return null
                throw e
            }
            if (activeOnly && accountManager.findById(accountId)?.isFinishedSetup != true) return null

            backendCache[account.id] = BackendContainer(
                backend,
                account.incomingServerSettings,
                account.outgoingServerSettings,
                account.folderPathDelimiter,
            )
            backend
        }

        notifyListeners(accountId)

        return newBackend
    }

    private fun isBackendStillValid(container: BackendContainer, account: LegacyAccount): Boolean {
        return container.incomingServerSettings == account.incomingServerSettings &&
            container.outgoingServerSettings == account.outgoingServerSettings &&
            container.folderPathDelimiter == account.folderPathDelimiter
    }

    fun removeBackend(accountId: AccountId) {
        synchronized(backendCache) {
            backendCache.remove(accountId)
        }

        notifyListeners(accountId)
    }

    private fun createBackend(account: LegacyAccount): Backend {
        val serverType = account.incomingServerSettings.type
        val backendFactory = backendFactories[serverType] ?: error("Unsupported account type")
        return backendFactory.createBackend(account)
    }

    fun addListener(listener: BackendChangedListener) {
        listeners.add(listener)
    }

    fun removeListener(listener: BackendChangedListener) {
        listeners.remove(listener)
    }

    private fun notifyListeners(accountId: AccountId) {
        for (listener in listeners) {
            listener.onBackendChanged(accountId)
        }
    }
}

private data class BackendContainer(
    val backend: Backend,
    val incomingServerSettings: ServerSettings,
    val outgoingServerSettings: ServerSettings,
    val folderPathDelimiter: String,
)

fun interface BackendChangedListener {
    fun onBackendChanged(accountId: AccountId)
}


/** Destructive replay must use the account that passed the command's mailbox checks. */
interface SnapshotFolderDeleteFactory {
    fun deleteAllMessages(account: LegacyAccount, folderServerId: String)
}
