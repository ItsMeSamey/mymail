package app.smallthings.email.legacy.account

import app.smallthings.email.compat.feature.account.common.AccountCommonExternalContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.legacy.backends.toImapServerSettings
import app.smallthings.email.legacy.mail.ServerSettings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.logging.Log

private const val TAG = "AccountStateLoader"

class AccountStateLoader(
    private val accountManager: LegacyAccountManager,
    private val coroutineDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AccountCommonExternalContract.AccountStateLoader {

    @Suppress("TooGenericExceptionCaught")
    override suspend fun loadAccountState(accountId: AccountId): AccountState? {
        return try {
            withContext(coroutineDispatcher) {
                load(accountId)
            }
        } catch (e: Exception) {
            Log.e(TAG, e, "Error while loading account")

            null
        }
    }

    private fun load(accountId: AccountId): AccountState? {
        return accountManager.findById(accountId)?.let { mapToAccountState(it) }
    }

    private fun mapToAccountState(account: LegacyAccount): AccountState {
        return AccountState(
            id = account.id,
            emailAddress = account.email,
            incomingServerSettings = account.incomingServerSettingsExtra,
            outgoingServerSettings = account.outgoingServerSettings,
            authorizationState = AuthorizationState(account.oAuthState),
            isHideUserAgent = account.isHideUserAgent,
        )
    }
}

private val LegacyAccount.incomingServerSettingsExtra: ServerSettings
    get() = when (incomingServerSettings.type) {
        Protocols.IMAP -> toImapServerSettings()
        else -> incomingServerSettings
    }
