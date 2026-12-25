package app.smallthings.email.legacy.backends

import android.content.Context
import app.smallthings.email.backend.api.BackendFactory
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.core.android.account.Expunge
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.requireAccount
import app.smallthings.email.core.preference.clientid.ClientIdPreference
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.backend.SnapshotFolderDeleteFactory
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.backend.imap.ImapBackend
import app.smallthings.email.legacy.backend.imap.ImapPushConfigProvider
import app.smallthings.email.legacy.backend.pop3.Pop3Backend
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage
import app.smallthings.email.legacy.mail.oauth.OAuth2TokenProvider
import app.smallthings.email.legacy.mail.oauth.OAuth2TokenProviderFactory
import app.smallthings.email.legacy.mail.power.PowerManager
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshManager
import app.smallthings.email.legacy.mail.store.imap.ImapClientInfo
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.store.imap.ImapStoreConfig
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.autoDetectNamespace
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdCustomName
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdCustomVersion
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdOauthClientId
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdOauthRedirectUri
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdPresetKey
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.pathPrefix
import app.smallthings.email.legacy.mail.store.imap.resolveImapClientInfo
import app.smallthings.email.legacy.mail.store.pop3.Pop3Store
import app.smallthings.email.legacy.mail.transport.smtp.SmtpTransport
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map

fun LegacyAccount.toImapServerSettings(): ServerSettings {
    val serverSettings = incomingServerSettings
    return serverSettings.copy(
        extra = ImapStoreSettings.createExtra(
            autoDetectNamespace = serverSettings.autoDetectNamespace,
            pathPrefix = serverSettings.pathPrefix,
            useCompression = useCompression,
            sendClientInfo = isSendClientInfoEnabled,
            clientIdPresetKey = serverSettings.clientIdPresetKey,
            clientIdCustomName = serverSettings.clientIdCustomName,
            clientIdCustomVersion = serverSettings.clientIdCustomVersion,
            clientIdOauthClientId = serverSettings.clientIdOauthClientId,
            clientIdOauthRedirectUri = serverSettings.clientIdOauthRedirectUri,
        ),
    )
}

class AccountAuthStateStorage(
    private val accountManager: LegacyAccountManager,
    account: LegacyAccount,
) : AuthStateStorage {
    private val accountId = account.id
    private val incoming = account.incomingServerSettings.snapshot()
    private val outgoing = account.outgoingServerSettings.snapshot()
    private val wasFinished = account.isFinishedSetup

    override fun getAuthorizationState(): String? {
        val account = accountManager.findById(accountId) ?: throw staleBinding()
        if (!hasSameBinding(account)) throw staleBinding()
        return account.oAuthState
    }

    override fun updateAuthorizationState(authorizationState: String?) {
        if (!updateIfCurrent(authorizationState) { true }) throw staleBinding()
    }

    override fun updateAuthorizationStateIfUnchanged(expected: String?, authorizationState: String?): Boolean {
        if (expected == authorizationState) {
            // A synchronized account snapshot is sufficient when no persistence is needed.
            val current = accountManager.findById(accountId) ?: return false
            return hasSameBinding(current) && current.oAuthState == expected
        }
        return updateIfCurrent(authorizationState) { it == expected }
    }

    private fun updateIfCurrent(authorizationState: String?, matchesState: (String?) -> Boolean): Boolean {
        return try {
            accountManager.updateSync(accountId) { account ->
                // Abort the synchronized transform before the manager can persist a stale update.
                if (!hasSameBinding(account) || !matchesState(account.oAuthState)) throw BindingChanged()
                account.copy(oAuthState = authorizationState)
            } != null
        } catch (_: BindingChanged) {
            false
        }
    }

    private class BindingChanged : RuntimeException()

    private fun hasSameBinding(account: LegacyAccount): Boolean =
        account.isFinishedSetup == wasFinished &&
            account.incomingServerSettings == incoming &&
            account.outgoingServerSettings == outgoing

    private fun staleBinding() = IOException("Account settings changed; retry the connection")

    private fun ServerSettings.snapshot(): ServerSettings = copy(extra = extra.toMap())
}

/**
 * [ImapStoreConfig] that reads the latest account settings on every call.
 *
 * The IMAP store lives as long as the cached backend, so settings changed in the meantime (e.g. "subscribed folders
 * only") must not be read from a copy of the account taken when the backend was created.
 */
internal class AccountImapStoreConfig(
    private val accountManager: LegacyAccountManager,
    private val accountId: AccountId,
    private val clientInfo: ImapClientInfo,
) : ImapStoreConfig {
    override val logLabel: String
        get() = accountId.toString()

    override fun isSubscribedFoldersOnly(): Boolean = account?.isSubscribedFoldersOnly ?: false

    override fun isExpungeImmediately(): Boolean = account?.expungePolicy == Expunge.EXPUNGE_IMMEDIATELY

    override fun clientInfo(): ImapClientInfo = clientInfo

    override fun clientInfoProvider(): () -> ImapClientInfo? = {
        account?.let { current ->
            val settings = current.incomingServerSettings
            resolveImapClientInfo(
                isSendClientInfo = current.isSendClientInfoEnabled && !current.isHideUserAgent,
                perAccountPresetKey = settings.clientIdPresetKey,
                perAccountCustomName = settings.clientIdCustomName,
                perAccountCustomVersion = settings.clientIdCustomVersion,
                defaultPresetKey = ClientIdPreference.EMAIL_MOBILE_KEY,
                defaultClientInfo = clientInfo,
            )
        }
    }

    private val account: LegacyAccount?
        get() = accountManager.findById(accountId)
}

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

interface Pop3BackendFactory : BackendFactory

class DefaultPop3BackendFactory(
    private val accountManager: LegacyAccountManager,
    private val backendStorageFactory: BackendStorageFactory,
    private val trustedSocketFactory: TrustedSocketFactory,
) : Pop3BackendFactory {

    override fun createBackend(accountId: AccountId): Backend = createBackend(accountManager.requireAccount(accountId))

    override fun createBackend(account: LegacyAccount): Backend {
        // TODO: should we pass the account name or userId here?
        val accountName = account.profile.name
        val backendStorage = backendStorageFactory.createBackendStorage(account.id)
        val pop3Store = createPop3Store(account)
        val smtpTransport = createSmtpTransport(account)
        return Pop3Backend(accountName, backendStorage, pop3Store, smtpTransport)
    }

    private fun createPop3Store(account: LegacyAccount): Pop3Store {
        val serverSettings = account.incomingServerSettings
        return Pop3Store(serverSettings, trustedSocketFactory)
    }

    private fun createSmtpTransport(account: LegacyAccount): SmtpTransport {
        val serverSettings = account.outgoingServerSettings
        val oauth2TokenProvider: OAuth2TokenProvider? = null
        return SmtpTransport(serverSettings, trustedSocketFactory, oauth2TokenProvider)
    }
}

class RealOAuth2TokenProviderFactory(
    private val context: Context,
) : OAuth2TokenProviderFactory {
    override fun create(authStateStorage: AuthStateStorage): OAuth2TokenProvider {
        return RealOAuth2TokenProvider(context, authStateStorage)
    }
}
