package app.smallthings.email.app.common.account

import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_MAXIMUM_AUTO_DOWNLOAD_MESSAGE_SIZE
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_MESSAGE_FORMAT
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_MESSAGE_FORMAT_AUTO
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_MESSAGE_READ_RECEIPT
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_QUOTED_TEXT_SHOWN
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_QUOTE_PREFIX
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_QUOTE_STYLE
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_REMOTE_SEARCH_NUM_RESULTS
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_REPLY_AFTER_QUOTE
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_RINGTONE_URI
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_SORT_ASCENDING
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_SORT_TYPE
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_STRIP_SIGNATURE
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_SYNC_INTERVAL
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_VISIBLE_LIMIT
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.NO_OPENPGP_KEY
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.UNASSIGNED_ACCOUNT_NUMBER
import app.smallthings.email.core.android.account.Expunge
import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.feature.notification.NotificationLight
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
            signatureUse = false,
            signature = null,
            description = resourceProvider.defaultIdentityDescription(),
        )

        return account.copy(
            automaticCheckIntervalMinutes = DEFAULT_SYNC_INTERVAL,
            idleRefreshMinutes = 24,
            displayCount = DEFAULT_VISIBLE_LIMIT,
            accountNumber = UNASSIGNED_ACCOUNT_NUMBER,
            isNotifyNewMail = true,
            folderNotifyNewMailMode = FolderMode.ALL,
            isNotifySync = false,
            isNotifySelfNewMail = true,
            isNotifyContactsMailOnly = false,
            isIgnoreChatMessages = false,
            messagesNotificationChannelVersion = 0,
            folderDisplayMode = FolderMode.NOT_SECOND_CLASS,
            folderSyncMode = FolderMode.FIRST_CLASS,
            folderPushMode = FolderMode.NONE,
            sortType = DEFAULT_SORT_TYPE,
            sortAscending = mapOf(DEFAULT_SORT_TYPE to DEFAULT_SORT_ASCENDING),
            showPictures = ShowPictures.NEVER,
            isSignatureBeforeQuotedText = false,
            expungePolicy = Expunge.EXPUNGE_IMMEDIATELY,
            importedAutoExpandFolder = null,
            legacyInboxFolder = null,
            maxPushFolders = 10,
            isSubscribedFoldersOnly = false,
            maximumPolledMessageAge = -1,
            maximumAutoDownloadMessageSize = DEFAULT_MAXIMUM_AUTO_DOWNLOAD_MESSAGE_SIZE,
            messageFormat = DEFAULT_MESSAGE_FORMAT,
            isMessageFormatAuto = DEFAULT_MESSAGE_FORMAT_AUTO,
            isMessageReadReceipt = DEFAULT_MESSAGE_READ_RECEIPT,
            quoteStyle = DEFAULT_QUOTE_STYLE,
            quotePrefix = DEFAULT_QUOTE_PREFIX,
            isDefaultQuotedTextShown = DEFAULT_QUOTED_TEXT_SHOWN,
            isReplyAfterQuote = DEFAULT_REPLY_AFTER_QUOTE,
            isStripSignature = DEFAULT_STRIP_SIGNATURE,
            isSyncRemoteDeletions = true,
            openPgpKey = NO_OPENPGP_KEY,
            isRemoteSearchFullText = false,
            remoteSearchNumResults = DEFAULT_REMOTE_SEARCH_NUM_RESULTS,
            isUploadSentMessages = true,
            isMarkMessageAsReadOnView = true,
            isMarkMessageAsReadOnDelete = true,
            isAlwaysShowCcBcc = false,
            lastSyncTime = 0L,
            lastFolderListRefreshTime = 0L,
            archiveFolderSelection = SpecialFolderSelection.AUTOMATIC,
            draftsFolderSelection = SpecialFolderSelection.AUTOMATIC,
            sentFolderSelection = SpecialFolderSelection.AUTOMATIC,
            spamFolderSelection = SpecialFolderSelection.AUTOMATIC,
            trashFolderSelection = SpecialFolderSelection.AUTOMATIC,
            identities = listOf(identity),
            notificationSettings = NotificationSettings(
                isRingEnabled = true,
                ringtone = DEFAULT_RINGTONE_URI,
                light = NotificationLight.Disabled,
                vibration = NotificationVibration.DEFAULT,
            ),
        )
    }

    override fun applyOverwrites(account: LegacyAccount, storage: Storage): LegacyAccount {
        val notifyNewMail: Boolean
        val notifySelfNewMail: Boolean

        if (storage.contains("${account.id}.notifyNewMail")) {
            notifyNewMail = storage.getBoolean("${account.id}.notifyNewMail", false)
            notifySelfNewMail = storage.getBoolean("${account.id}.notifySelfNewMail", true)
        } else {
            notifyNewMail = featureFlagProvider.provide(
                GeneratedFeatureFlagKey.EMAIL_NOTIFICATION_DEFAULT,
            ).whenEnabledOrNot(
                onEnabled = { true },
                onDisabledOrUnavailable = { false },
            )

            notifySelfNewMail = featureFlagProvider.provide(
                GeneratedFeatureFlagKey.EMAIL_NOTIFICATION_DEFAULT,
            ).whenEnabledOrNot(
                onEnabled = { true },
                onDisabledOrUnavailable = { false },
            )
        }

        return account.copy(
            isNotifyNewMail = notifyNewMail,
            isNotifySelfNewMail = notifySelfNewMail,
        )
    }
}
