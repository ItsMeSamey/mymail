package app.smallthings.email.app.common.feature.account

import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.legacy.Core
import app.smallthings.email.legacy.LocalKeyStoreManager
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.job.MailSyncWorkerManager
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.preferences.UnifiedInboxConfigurator
import java.util.concurrent.ExecutionException
import kotlinx.coroutines.runBlocking
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountRepository
import app.smallthings.email.feature.account.avatar.AvatarImageRepository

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
    private val logger: Logger,
    private val removalGate: AccountRemovalGate? = null,
) {

    fun removeAccount(accountId: AccountId) {
        val gate = removalGate
        if (gate == null) {
            removeAccountData(accountId)
        } else {
            gate.remove(accountId.toString()) { removeAccountData(accountId) }
        }
        // A retry can arrive after the account was already deleted. Wait for the exact
        // work cancellation outside both the retirement gate and the scheduler monitor.
        try {
            mailSyncWorkerManager.cancelMailSyncIfMissing(accountId)?.result?.get()
        } catch (failure: ExecutionException) {
            throw MailSyncCleanupException(failure)
        }
    }

    private fun removeAccountData(accountId: AccountId) {
        val account = accountManager.findById(accountId)
        if (account == null) {
            logger.warn(TAG) { "Can't remove account with UUID $accountId because it doesn't exist." }
            return
        }

        logger.verbose(TAG) { "Removing account '$accountId'…" }

        removeLocalStore(accountId)
        messageStoreManager.removeMessageStore(accountId)
        messagingController.deleteAccount(accountId)
        removeBackend(accountId)

        accountRepository.delete(accountId)
        removeAvatar(accountId)

        removeCertificates(account)
        Core.setServicesEnabled()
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
