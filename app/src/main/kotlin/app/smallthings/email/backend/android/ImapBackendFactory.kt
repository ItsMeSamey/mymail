package app.smallthings.email.legacy.backends

import app.smallthings.email.legacy.backend.SnapshotFolderDeleteFactory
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
import app.smallthings.email.core.android.account.requireAccount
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
) : ImapBackendFactory, SnapshotFolderDeleteFactory {
    override fun createBackend(accountId: AccountId): Backend = createBackend(accountManager.requireAccount(accountId))

    override fun createBackend(account: LegacyAccount): Backend {
        return createBackend(account, createImapStore(account))
    }

    override fun deleteAllMessages(account: LegacyAccount, folderServerId: String) {
        val store = createImapStore(account)
        try {
            createBackend(account, store).deleteAllMessages(folderServerId)
        } finally {
            store.closeAllConnections()
        }
    }

    private fun createBackend(account: LegacyAccount, imapStore: ImapStore): Backend {
        // TODO: should we pass the account name or userId here?
        val accountName = account.profile.name
        val backendStorage = backendStorageFactory.createBackendStorage(account.id)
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
            createOAuth2TokenProvider(account)
        } else {
            null
        }

        val config = AccountImapStoreConfig(
            accountManager = accountManager,
            accountId = account.id,
            clientInfo = ImapClientInfo(appName = clientInfoAppName, appVersion = clientInfoAppVersion),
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
            createOAuth2TokenProvider(account)
        } else {
            null
        }

        return SmtpTransport(serverSettings, trustedSocketFactory, oauth2TokenProvider)
    }

    private fun createOAuth2TokenProvider(account: LegacyAccount): RealOAuth2TokenProvider {
        val authStateStorage = AccountAuthStateStorage(accountManager, account)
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
