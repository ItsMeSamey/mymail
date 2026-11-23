package app.smallthings.email.legacy.backends

import app.smallthings.email.legacy.mail.store.imap.ImapClientInfo
import app.smallthings.email.legacy.mail.store.imap.ImapStoreConfig
import app.smallthings.email.core.android.account.Expunge
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.core.preference.clientid.ClientIdPreference
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdPresetKey
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdCustomName
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdCustomVersion
import app.smallthings.email.legacy.mail.store.imap.resolveImapClientInfo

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
