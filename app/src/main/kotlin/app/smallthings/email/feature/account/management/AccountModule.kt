package app.smallthings.email.legacy.account

import android.content.Context
import app.smallthings.email.compat.feature.account.common.AccountCommonExternalContract
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract
import app.smallthings.email.compat.feature.account.setup.AccountSetupExternalContract
import app.smallthings.email.compat.feature.settings.import.SettingsImportExternalContract
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.usecase.GetDefaultAccountId
import app.smallthings.email.legacy.Core
import app.smallthings.email.legacy.controller.MessagingController
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.dsl.module

val newAccountModule = module {
    factory<AccountSetupExternalContract.AccountOwnerNameProvider> {
        AccountOwnerNameProvider(
            accountManager = get(),
            getDefaultAccountId = get(),
        )
    }

    factory<AccountCommonExternalContract.AccountStateLoader> {
        AccountStateLoader(
            accountManager = get(),
        )
    }

    factory<AccountEditExternalContract.AccountServerSettingsUpdater> {
        AccountServerSettingsUpdater(
            accountManager = get(),
        )
    }

    factory<SettingsImportExternalContract.AccountActivator> {
        AccountActivator(
            context = get(),
            accountManager = get(),
            messagingController = get(),
        )
    }
}

/**
 * Activate account after server password(s) have been provided on settings import.
 */
class AccountActivator(
    private val context: Context,
    private val accountManager: LegacyAccountManager,
    private val messagingController: MessagingController,
) : SettingsImportExternalContract.AccountActivator {
    override fun enableAccount(accountId: AccountId) {
        // Start services if necessary
        Core.setServicesEnabled(context)

        // Get list of folders from remote server
        messagingController.refreshFolderList(accountId)
    }

    override fun saveAccountPasswords(
        accountId: AccountId,
        incomingServerPassword: String?,
        outgoingServerPassword: String?,
    ) {
        accountManager.updateSync(accountId) { account ->
            var updatedAccount = account

            if (incomingServerPassword != null) {
                val newIncoming = updatedAccount.incomingServerSettings.newPassword(incomingServerPassword)
                updatedAccount = updatedAccount.copy(incomingServerSettings = newIncoming)
            }

            if (outgoingServerPassword != null) {
                val newOutgoing = updatedAccount.outgoingServerSettings.newPassword(outgoingServerPassword)
                updatedAccount = updatedAccount.copy(outgoingServerSettings = newOutgoing)
            }

            updatedAccount
        } ?: error("Imported account no longer exists")
    }
}

// TODO move to feature account
class AccountOwnerNameProvider(
    private val accountManager: LegacyAccountManager,
    private val getDefaultAccountId: GetDefaultAccountId,
    private val coroutineDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AccountSetupExternalContract.AccountOwnerNameProvider {
    override suspend fun getOwnerName(): String? {
        return withContext(coroutineDispatcher) {
            getDefaultAccountId()?.let {
                accountManager.findById(it)?.senderName
            }
        }
    }
}
