package app.smallthings.email.legacy.backends

import android.content.Context
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.backend.imap.ImapBackend
import app.smallthings.email.legacy.backend.imap.ImapPushConfigProvider
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.power.PowerManager
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshManager
import app.smallthings.email.legacy.mail.store.imap.ImapClientInfo
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.transport.smtp.SmtpTransport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import app.smallthings.email.backend.api.BackendFactory
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.preference.clientid.ClientIdPreferenceManager
import app.smallthings.email.feature.account.AccountId

interface ImapBackendFactory : BackendFactory

@Suppress("LongParameterList")
class DefaultImapBackendFactory(
    private val accountManager: LegacyAccountManager,
    private val powerManager: PowerManager,
    private val idleRefreshManager: IdleRefreshManager,
    private val backendStorageFactory: BackendStorageFactory,
    private val trustedSocketFactory: TrustedSocketFactory,
    private val context: Context,
    private val clientInfoAppName: String,
    private val clientInfoAppVersion: String,
    private val clientIdPreferenceManager: ClientIdPreferenceManager,
) : ImapBackendFactory {
    override fun createBackend(accountId: AccountId): Backend {
        val account = accountManager.findById(accountId) ?: error("Account not found: $accountId")
        // TODO: should we pass the account name or userId here?
        val accountName = account.profile.name
        val backendStorage = backendStorageFactory.createBackendStorage(accountId)
        val imapStore = createImapStore(account)
        val pushConfigProvider = createPushConfigProvider(account)
        val smtpTransport = createSmtpTransport(account)

        return ImapBackend(
            accountName,
            backendStorage,
            imapStore,
            powerManager,
            idleRefreshManager,
            pushConfigProvider,
            smtpTransport,
        )
    }

    private fun createImapStore(account: LegacyAccount): ImapStore {
        val serverSettings = account.toImapServerSettings()

        val oAuth2TokenProvider = if (serverSettings.authenticationType == AuthType.XOAUTH2) {
            createOAuth2TokenProvider(account.id)
        } else {
            null
        }

        val config = AccountImapStoreConfig(
            accountManager = accountManager,
            accountId = account.id,
            clientInfo = ImapClientInfo(appName = clientInfoAppName, appVersion = clientInfoAppVersion),
            clientIdPresetKey = { clientIdPreferenceManager.getConfig().presetKey },
        )
        return ImapStore.create(
            serverSettings,
            config,
            trustedSocketFactory,
            oAuth2TokenProvider,
        )
    }

    private fun createSmtpTransport(account: LegacyAccount): SmtpTransport {
        val serverSettings = account.outgoingServerSettings
        val oauth2TokenProvider = if (serverSettings.authenticationType == AuthType.XOAUTH2) {
            createOAuth2TokenProvider(account.id)
        } else {
            null
        }

        return SmtpTransport(serverSettings, trustedSocketFactory, oauth2TokenProvider)
    }

    private fun createOAuth2TokenProvider(accountId: AccountId): RealOAuth2TokenProvider {
        val authStateStorage = AccountAuthStateStorage(accountManager, accountId)
        return RealOAuth2TokenProvider(context, authStateStorage)
    }

    private fun createPushConfigProvider(account: LegacyAccount) = object : ImapPushConfigProvider {
        override val maxPushFoldersFlow: Flow<Int>
            get() = accountManager.observeById(account.id)
                .filterNotNull()
                .map { it.maxPushFolders }
                .distinctUntilChanged()

        override val idleRefreshMinutesFlow: Flow<Int>
            get() = accountManager.observeById(account.id)
                .filterNotNull()
                .map { it.idleRefreshMinutes }
                .distinctUntilChanged()
    }
}
