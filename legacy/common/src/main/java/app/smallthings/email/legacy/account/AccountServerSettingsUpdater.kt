package app.smallthings.email.legacy.account

import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract.AccountUpdaterFailure
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract.AccountUpdaterResult
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.autoDetectNamespace
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdCustomName
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdCustomVersion
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdOauthClientId
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdOauthRedirectUri
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdPresetKey
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.isSendClientInfo
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.isUseCompression
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.pathPrefix
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.smallthings.email.core.android.account.ExistingMailboxScopeChangeException
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.logging.Log

private const val TAG = "AccountServerSettingsUpdater"

class AccountServerSettingsUpdater(
    private val accountManager: LegacyAccountManager,
    private val coroutineDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AccountEditExternalContract.AccountServerSettingsUpdater {

    override suspend fun checkIncomingMailboxScope(
        accountId: AccountId,
        serverSettings: ServerSettings,
    ): AccountUpdaterFailure? = withContext(coroutineDispatcher) {
        val account = accountManager.findById(accountId)
            ?: return@withContext AccountUpdaterFailure.AccountNotFound(accountId)
        val matchesMailbox = account.incomingServerSettings.captureIncomingMailboxScope()
        if (matchesMailbox(serverSettings)) null else AccountUpdaterFailure.MailboxChangeRequiresNewAccount
    }

    @Suppress("TooGenericExceptionCaught")
    override suspend fun updateServerSettings(
        accountId: AccountId,
        isIncoming: Boolean,
        serverSettings: ServerSettings,
        authorizationState: AuthorizationState?,
    ): AccountUpdaterResult {
        return try {
            withContext(coroutineDispatcher) {
                updateSettings(accountId, isIncoming, serverSettings, authorizationState)
            }
        } catch (_: ExistingMailboxScopeChangeException) {
            AccountUpdaterResult.Failure(AccountUpdaterFailure.MailboxChangeRequiresNewAccount)
        } catch (error: Exception) {
            Log.e(TAG, error, "Error while updating account server settings with UUID %s", accountId)

            AccountUpdaterResult.Failure(AccountUpdaterFailure.UnknownError(error))
        }
    }

    private fun updateSettings(
        accountId: AccountId,
        isIncoming: Boolean,
        serverSettings: ServerSettings,
        authorizationState: AuthorizationState?,
    ): AccountUpdaterResult {
        accountManager.updateSync(accountId) { account ->
            updateServerSettings(account, isIncoming, serverSettings, authorizationState)
        } ?: return AccountUpdaterResult.Failure(AccountUpdaterFailure.AccountNotFound(accountId))

        return AccountUpdaterResult.Success(accountId)
    }

    private fun updateServerSettings(
        account: LegacyAccount,
        isIncoming: Boolean,
        serverSettings: ServerSettings,
        authorizationState: AuthorizationState?,
    ): LegacyAccount {
        return if (isIncoming) {
            if (serverSettings.type == Protocols.IMAP) {
                account.copy(
                    useCompression = serverSettings.isUseCompression,
                    isSendClientInfoEnabled = serverSettings.isSendClientInfo,
                    incomingServerSettings = serverSettings.copy(
                        extra = ImapStoreSettings.createExtra(
                            autoDetectNamespace = serverSettings.autoDetectNamespace,
                            pathPrefix = serverSettings.pathPrefix,
                            useCompression = serverSettings.isUseCompression,
                            sendClientInfo = serverSettings.isSendClientInfo,
                            clientIdPresetKey = serverSettings.clientIdPresetKey,
                            clientIdCustomName = serverSettings.clientIdCustomName,
                            clientIdCustomVersion = serverSettings.clientIdCustomVersion,
                            clientIdOauthClientId = serverSettings.clientIdOauthClientId,
                            clientIdOauthRedirectUri = serverSettings.clientIdOauthRedirectUri,
                        ),
                    ),
                    oAuthState = authorizationState?.value ?: account.oAuthState,
                )
            } else {
                account.copy(
                    incomingServerSettings = serverSettings,
                    oAuthState = authorizationState?.value ?: account.oAuthState,
                )
            }
        } else {
            account.copy(
                outgoingServerSettings = serverSettings,
                oAuthState = authorizationState?.value ?: account.oAuthState,
            )
        }
    }
}
