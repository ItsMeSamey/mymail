package app.smallthings.email.app.common.account

import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.AccountPreferences as Defaults
import app.smallthings.email.core.android.account.FixedAccountSettings
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.feature.notification.NotificationSettings
import app.smallthings.email.feature.notification.NotificationVibration

@Suppress("MagicNumber")
internal class DefaultAccountDefaultsProvider(
    private val resourceProvider: CoreResourceProvider,
    private val featureFlagProvider: FeatureFlagProvider,
) : AccountDefaultsProvider {

    @Suppress("LongMethod")
    override fun applyDefaults(account: LegacyAccount): LegacyAccount {
        val identity = Identity(
            signatureUse = Defaults.flag("signatureUse"),
            signature = null,
            description = resourceProvider.defaultIdentityDescription(),
        )

        val defaults = account.copy(
            automaticCheckIntervalMinutes = Defaults.number("automaticCheckIntervalMinutes"),
            accountNumber = Defaults.number("accountNumber"),
            isNotifyNewMail = Defaults.flag("notifyOnCreation"),
            folderNotifyNewMailMode = Defaults.mode("folderNotifyNewMailMode"),
            isNotifySelfNewMail = Defaults.flag("notifySelfNewMail"),
            messagesNotificationChannelVersion = Defaults.number("messagesNotificationChannelVersion"),
            folderDisplayMode = Defaults.mode("folderDisplayMode"),
            folderSyncMode = Defaults.mode("folderSyncMode"),
            folderPushMode = Defaults.mode("folderPushMode"),
            sortType = Defaults.sort,
            sortAscending = mapOf(Defaults.sort to Defaults.flag("sortAscending")),
            showPictures = Defaults.pictures,
            isSignatureBeforeQuotedText = Defaults.flag("signatureBeforeQuotedText"),
            expungePolicy = Defaults.expunge,
            importedAutoExpandFolder = null,
            legacyInboxFolder = null,
            maxPushFolders = Defaults.number("maxPushFolders"),
            isSubscribedFoldersOnly = Defaults.flag("subscribedFoldersOnly"),
            quoteStyle = Defaults.quote,
            isSyncRemoteDeletions = Defaults.flag("syncRemoteDeletions"),
            openPgpKey = Defaults.long("cryptoKey"),
            isRemoteSearchFullText = Defaults.flag("remoteSearchFullText"),
            remoteSearchNumResults = Defaults.number("remoteSearchNumResults"),
            isUploadSentMessages = Defaults.flag("uploadSentMessages"),
            lastSyncTime = Defaults.long("lastSyncTime"),
            lastFolderListRefreshTime = Defaults.long("lastFolderListRefreshTime"),
            archiveFolderSelection = Defaults.selection,
            draftsFolderSelection = Defaults.selection,
            sentFolderSelection = Defaults.selection,
            spamFolderSelection = Defaults.selection,
            trashFolderSelection = Defaults.selection,
            identities = listOf(identity),
            notificationSettings = NotificationSettings(
                isRingEnabled = Defaults.flag("ring"),
                ringtone = Defaults.ringtone,
                light = Defaults.light,
                vibration = NotificationVibration.DEFAULT,
            ),
        )
        return FixedAccountSettings.applyTo(defaults)
    }

    override fun applyOverwrites(account: LegacyAccount, storage: Storage): LegacyAccount {
        val stored = storage.contains("${account.id}.notifyNewMail")
        // A missing primary key ignores the self-only entry. Read the flag
        // independently for each field, as the provider may change.
        fun notification(name: String) = if (stored) {
            storage.getBoolean("${account.id}.$name", Defaults.flag(name))
        } else {
            featureFlagProvider.provide(GeneratedFeatureFlagKey.EMAIL_NOTIFICATION_DEFAULT)
                .whenEnabledOrNot(onEnabled = { true }, onDisabledOrUnavailable = { false })
        }
        return account.copy(
            isNotifyNewMail = notification("notifyNewMail"),
            isNotifySelfNewMail = notification("notifySelfNewMail"),
        )
    }
}
