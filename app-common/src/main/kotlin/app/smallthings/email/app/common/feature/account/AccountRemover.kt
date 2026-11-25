package app.smallthings.email.app.common.feature.account

import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.legacy.Core
import app.smallthings.email.legacy.LocalKeyStoreManager
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.job.MailSyncWorkerManager
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.preferences.UnifiedInboxConfigurator
import java.util.UUID
import java.util.concurrent.ExecutionException
import kotlinx.coroutines.runBlocking
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountRepository
import app.smallthings.email.feature.account.avatar.AvatarImageRepository
import app.smallthings.email.feature.account.settings.api.BackgroundAccountRemover

private const val TAG = "AccountRemover"

/**
 * Removes an account and all associated data.
 */
class AccountRemover(
    private val localStoreProvider: LocalStoreProvider,
    private val messagingController: MessagingController,
    private val backendManager: BackendManager,
    private val localKeyStoreManager: LocalKeyStoreManager,
    private val accountManager: LegacyAccountManager,
    private val accountRepository: AccountRepository,
    private val unifiedInboxConfigurator: UnifiedInboxConfigurator,
    private val avatarImageRepository: AvatarImageRepository,
    private val messageStoreManager: MessageStoreManager,
    private val mailSyncWorkerManager: MailSyncWorkerManager,
    private val backgroundAccountRemover: BackgroundAccountRemover,
    private val logger: Logger,
    private val removalGate: AccountRemovalGate? = null,
) {

    /** Explicit synchronous removal of the current account. */
    fun removeAccount(accountId: AccountId) {
        synchronized(accountRepository) {
            accountManager.findById(accountId)?.let(::retireAccount)
        }
        cancelMailSyncIfMissing(accountId)
    }

    fun removeAccountIfOwned(accountId: AccountId, removalId: String?) {
        // The singleton repository serializes deletion, including calls through DeleteAccount.
        // Keep the account published until all destructive UUID-scoped actions have finished.
        synchronized(accountRepository) {
            removeIfOwned(accountId, removalId)
        }
        cancelMailSyncIfMissing(accountId)
    }

    private fun cancelMailSyncIfMissing(accountId: AccountId) {
        // A retry can arrive after deletion. Wait for this account's cancellation
        // outside the repository, retirement, and scheduler locks.
        try {
            mailSyncWorkerManager.cancelMailSyncIfMissing(accountId)?.result?.get()
        } catch (failure: ExecutionException) {
            throw MailSyncCleanupException(failure)
        }
    }

    private fun removeIfOwned(accountId: AccountId, removalId: String?) {
        val account = accountManager.findById(accountId) ?: return
        if (account.isFinishedSetup || account.removalId != removalId) return
        if (removalId == null) {
            // UUID-only work predates ownership tickets. Issue fresh work without entering retirement.
            val ticket = UUID.randomUUID().toString()
            val claimed = accountManager.updateSync(accountId) {
                if (!it.isFinishedSetup && it.removalId == null) it.copy(removalId = ticket) else it
            }
            if (claimed?.removalId == ticket) {
                backgroundAccountRemover.resumeAccountRemovalAsync(accountId, ticket)
            }
            return
        }
        retireAccount(account)
    }

    private fun retireAccount(account: LegacyAccount) {
        val gate = removalGate
        if (gate == null) {
            removeAccountData(account)
        } else {
            gate.remove(account.id.toString()) { removeAccountData(account) }
        }
    }

    private fun removeAccountData(account: LegacyAccount) {
        val accountId = account.id
        logger.verbose(TAG) { "Removing account '$accountId'…" }

        removeLocalStore(accountId)
        messageStoreManager.removeMessageStore(accountId)
        messagingController.deleteAccount(accountId)
        removeBackend(accountId)

        removeAvatar(accountId)
        removeCertificates(account)
        accountRepository.delete(accountId)
        Core.reconcileComponentsAfterRemoval()
        unifiedInboxConfigurator.configureUnifiedInbox()

        logger.verbose(TAG) { "Finished removing account '$accountId'." }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun removeAvatar(accountId: AccountId) {
        runBlocking {
            try {
                avatarImageRepository.delete(accountId)
            } catch (e: Exception) {
                logger.error(tag = TAG, throwable = e) { "Failed to remove avatar for account $accountId" }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun removeLocalStore(accountId: AccountId) {
        try {
            val localStore = localStoreProvider.getInstance(accountId)
            localStore.delete()
        } catch (e: Exception) {
            logger.error(tag = TAG, throwable = e) { "Error removing message database for account $accountId" }
        }

        localStoreProvider.removeInstance(accountId)
    }

    @Suppress("TooGenericExceptionCaught")
    private fun removeBackend(accountId: AccountId) {
        try {
            backendManager.removeBackend(accountId)
        } catch (e: Exception) {
            logger.error(tag = TAG, throwable = e) { "Failed to reset remote store for account $accountId" }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun removeCertificates(account: LegacyAccount) {
        try {
            localKeyStoreManager.deleteCertificates(account)
        } catch (e: Exception) {
            logger.error(tag = TAG, throwable = e) { "Failed to remove certificates for account $account" }
        }
    }
}

internal class MailSyncCleanupException(cause: ExecutionException) : Exception(cause)
