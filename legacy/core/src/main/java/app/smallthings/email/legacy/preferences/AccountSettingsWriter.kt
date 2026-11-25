package app.smallthings.email.legacy.preferences

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.eygraber.uri.Uri as KmpUri
import com.eygraber.uri.toKmpUri
import app.smallthings.email.legacy.Core
import app.smallthings.email.legacy.mailstore.SpecialLocalFoldersCreator
import java.io.File
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_REPLY_AFTER_QUOTE
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.UNASSIGNED_ACCOUNT_NUMBER
import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.android.account.Expunge
import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.MessageFormat
import app.smallthings.email.core.android.account.QuoteStyle
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.AvatarImageRepository
import app.smallthings.email.feature.account.storage.legacy.serializer.ServerSettingsDtoSerializer
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.feature.notification.NotificationLight
import app.smallthings.email.feature.notification.NotificationSettings
import app.smallthings.email.feature.notification.NotificationVibration
import app.smallthings.email.feature.notification.VibratePattern
import app.smallthings.email.legacy.logging.Log.logger

private const val TAG = "AccountSettingsWriter"

/**
 * Saves imported account settings through the account manager and defers folder settings until folder creation.
 *
 * Used during settings import and account creation workflows to:
 * - Generate unique account identifiers and account display names
 * - Save account, server, and identity settings through the account manager
 * - Queue folder settings for folders that may not yet exist
 * - Assign unique notification channel versions
 * - Initialize special local folders for newly created/imported accounts
 */
internal class AccountSettingsWriter(
    private val accountManager: LegacyAccountManager,
    private val importedAccountPublisher: ImportedAccountPublisher,
    private val localFoldersCreator: SpecialLocalFoldersCreator,
    private val clock: Clock,
    private val generalSettingsManager: GeneralSettingsManager,
    serverSettingsDtoSerializer: ServerSettingsDtoSerializer,
    private val avatarImageRepository: AvatarImageRepository,
    private val context: Context,
    private val activateServices: () -> Unit = { Core.setServicesEnabled(context) },
) {
    private val serverSettingsWriter = ServerSettingsWriter(serverSettingsDtoSerializer, generalSettingsManager)

    /** Persist inherited privacy defaults before an import can replace application settings. */
    fun prepareForImport() {
        accountManager.findAll()
    }

    suspend fun write(account: ValidatedSettings.Account): Pair<AccountDescription, AccountDescription> {
        val originalAccountName = requireNotNull(account.name)
        val originalAccountId = AccountIdFactory.of(account.uuid)
        val originalAccount = AccountDescription(originalAccountName, originalAccountId.toString())

        val accountId = getUniqueAccountId(originalAccountId)
        val accountName = getUniqueAccountName(originalAccountName)
        val writtenAccount = AccountDescription(accountName, accountId.toString())

        val avatarImageUri = if (account.settings.enum("avatarType", AvatarTypeDto.MONOGRAM) == AvatarTypeDto.IMAGE) {
            account.decodeAvatarImage(accountId)
        } else {
            null
        }
        try {
            val importedAccount = createAccount(account, accountId, accountName, avatarImageUri)
            val preparedAccount = withContext(Dispatchers.IO) {
                localFoldersCreator.prepareImportedAccount(importedAccount)
            }
            val pendingFolderSettings = FolderSettingsWriter.pendingSettings(accountId, account.folders)
            // Once publication starts, let the preferences commit and cache update finish together.
            withContext(NonCancellable) {
                importedAccountPublisher.publishImportedAccount(preparedAccount, pendingFolderSettings)
            }
        } catch (error: Exception) {
            discardUnpublishedAvatarImage(accountId, avatarImageUri)
            throw error
        }

        activateImportedAccountServices()
        return originalAccount to writtenAccount
    }

    private inline fun <reified T : Enum<T>> InternalSettingsMap.enum(key: String, default: T): T =
        when (val value = this[key]) {
            null -> default
            is String -> enumValueOf(value)
            is T -> value
            else -> error("Invalid enum setting: $key")
        }

    @Suppress("LongMethod")
    private fun createAccount(
        account: ValidatedSettings.Account,
        accountId: AccountId,
        name: String,
        avatarImageUri: String?,
    ): LegacyAccount {
        val settings = account.settings
        fun bool(key: String): Boolean = settings[key] as? Boolean
            ?: (AccountSettingsDescriptions.SETTINGS[key]?.lastEntry()?.value?.defaultValue as Boolean)
        fun int(key: String): Int = settings[key] as? Int
            ?: (AccountSettingsDescriptions.SETTINGS[key]?.lastEntry()?.value?.defaultValue as Int)
        fun string(key: String) = settings[key] as? String

        val identities = account.identities.map { identity ->
            Identity(
                name = identity.name,
                email = identity.email,
                description = identity.description,
                signature = identity.settings["signature"] as? String,
                signatureUse = identity.settings["signatureUse"] as? Boolean ?: false,
                signatureIsHtml = identity.settings["signatureIsHtml"] as? Boolean ?: false,
                replyTo = identity.settings["replyTo"] as? String,
            )
        }
        val avatar = AvatarDto(
            accountId = accountId,
            avatarType = settings.enum("avatarType", AvatarTypeDto.MONOGRAM),
            avatarMonogram = string("avatarMonogram"),
            avatarImageUri = avatarImageUri ?: string("avatarImageUri"),
            avatarIconName = string("avatarIconName"),
        )
        val sortType = settings.enum("sortTypeEnum", SortType.SORT_DATE)
        val messageFormat = settings.enum("messageFormat", MessageFormat.HTML)
        val notificationSettings = NotificationSettings(
            isRingEnabled = bool("ring"),
            ringtone = string("ringtone"),
            light = settings.enum("notificationLight", NotificationLight.Disabled),
            vibration = NotificationVibration(
                isEnabled = bool("vibrate"),
                pattern = VibratePattern.deserialize(int("vibratePattern")),
                repeatCount = int("vibrateTimes"),
            ),
        )
        // A restored UUID must not reuse a previously existing notification channel ID.
        val channelVersion = clock.now().epochSeconds.toInt()
        return LegacyAccount(
            id = accountId,
            name = name,
            email = identities.first().email.orEmpty(),
            profile = ProfileDto(accountId, name, int("chipColor"), avatar),
            incomingServerSettings = serverSettingsWriter.createServerSettings(account.incoming),
            outgoingServerSettings = serverSettingsWriter.createServerSettings(account.outgoing),
            identities = identities,
            senderName = identities.first().name,
            alwaysBcc = string("alwaysBcc"),
            automaticCheckIntervalMinutes = int("automaticCheckIntervalMinutes"),
            displayCount = int("displayCount"),
            isNotifyNewMail = bool("notifyNewMail"),
            folderNotifyNewMailMode = settings.enum("folderNotifyNewMailMode", FolderMode.ALL),
            isNotifySelfNewMail = bool("notifySelfNewMail"),
            isNotifyContactsMailOnly = bool("notifyContactsMailOnly"),
            isIgnoreChatMessages = bool("ignoreChatMessages"),
            isNotifySync = bool("notifyMailCheck"),
            deletePolicy = DeletePolicy.fromInt(int("deletePolicy")),
            legacyInboxFolder = string("inboxFolderName"),
            importedDraftsFolder = string("draftsFolderName"),
            importedSentFolder = string("sentFolderName"),
            importedTrashFolder = string("trashFolderName"),
            importedArchiveFolder = string("archiveFolderName"),
            importedSpamFolder = string("spamFolderName"),
            importedAutoExpandFolder = string("autoExpandFolderName"),
            archiveFolderSelection = settings.enum("archiveFolderSelection", SpecialFolderSelection.AUTOMATIC),
            draftsFolderSelection = settings.enum("draftsFolderSelection", SpecialFolderSelection.AUTOMATIC),
            sentFolderSelection = settings.enum("sentFolderSelection", SpecialFolderSelection.AUTOMATIC),
            spamFolderSelection = settings.enum("spamFolderSelection", SpecialFolderSelection.AUTOMATIC),
            trashFolderSelection = settings.enum("trashFolderSelection", SpecialFolderSelection.AUTOMATIC),
            sortType = sortType,
            sortAscending = mapOf(sortType to bool("sortAscending")),
            showPictures = settings.enum("showPicturesEnum", ShowPictures.NEVER),
            // The account manager assigns the number when saving, using the same rule as for new accounts
            accountNumber = UNASSIGNED_ACCOUNT_NUMBER,
            messagesNotificationChannelVersion = channelVersion,
            isFinishedSetup = true,
            notificationSettings = notificationSettings,
            folderDisplayMode = settings.enum("folderDisplayMode", FolderMode.NOT_SECOND_CLASS),
            folderSyncMode = settings.enum("folderSyncMode", FolderMode.FIRST_CLASS),
            folderPushMode = settings.enum("folderPushMode", FolderMode.NONE),
            isSignatureBeforeQuotedText = bool("signatureBeforeQuotedText"),
            expungePolicy = settings.enum("expungePolicy", Expunge.EXPUNGE_IMMEDIATELY),
            isSyncRemoteDeletions = bool("syncRemoteDeletions"),
            maxPushFolders = int("maxPushFolders"),
            idleRefreshMinutes = int("idleRefreshMinutes"),
            isSubscribedFoldersOnly = bool("subscribedFoldersOnly"),
            maximumPolledMessageAge = int("maximumPolledMessageAge"),
            maximumAutoDownloadMessageSize = int("maximumAutoDownloadMessageSize"),
            messageFormat = messageFormat,
            isMessageFormatAuto = messageFormat == MessageFormat.AUTO,
            isMessageReadReceipt = bool("messageReadReceipt"),
            quoteStyle = settings.enum("quoteStyle", QuoteStyle.PREFIX),
            quotePrefix = string("quotePrefix"),
            isDefaultQuotedTextShown = bool("defaultQuotedTextShown"),
            isReplyAfterQuote = DEFAULT_REPLY_AFTER_QUOTE,
            isStripSignature = bool("stripSignature"),
            useCompression = bool("useCompression"),
            isSendClientInfoEnabled = bool("sendClientInfo"),
            isHideUserAgent = bool("hideUserAgent"),
            isHideTimeZone = bool("hideTimeZone"),
            isOpenPgpHideSignOnly = bool("openPgpHideSignOnly"),
            isOpenPgpEncryptSubject = bool("openPgpEncryptSubject"),
            isOpenPgpEncryptAllDrafts = bool("openPgpEncryptAllDrafts"),
            autocryptPreferEncryptMutual = bool("autocryptMutualMode"),
            isRemoteSearchFullText = bool("remoteSearchFullText"),
            remoteSearchNumResults = int("remoteSearchNumResults"),
            isUploadSentMessages = bool("uploadSentMessages"),
            isMarkMessageAsReadOnDelete = bool("markMessageAsReadOnDelete"),
            isAlwaysShowCcBcc = bool("alwaysShowCcBcc"),
            folderPathDelimiter = string("folderPathDelimiter") ?: "/",
        )
    }

    @Suppress("TooGenericExceptionCaught")
    private fun activateImportedAccountServices() {
        try {
            activateServices()
        } catch (_: Exception) {
            // The account is already committed. Normal app startup can activate its services again.
            logger.warn(TAG) { "Could not activate mail services after account import" }
        }
    }

    // Keep the backup UUID when it has no published account, including a retry using the same on-disk store.
    // A published account is never overwritten by import.
    private fun getUniqueAccountId(accountId: AccountId): AccountId {
        val existingAccount = accountManager.findById(accountId)
        return if (existingAccount != null) {
            AccountIdFactory.create()
        } else {
            accountId
        }
    }

    private fun getUniqueAccountName(accountName: String): String {
        val accounts = accountManager.findAll()
        if (!isAccountNameUsed(accountName, accounts)) {
            return accountName
        }

        // Account name is already in use. So generate a new one by appending " (x)", where x is the first
        // number >= 1 that results in an unused account name.
        for (i in 1..accounts.size) {
            val newAccountName = "$accountName ($i)"
            if (!isAccountNameUsed(newAccountName, accounts)) {
                return newAccountName
            }
        }

        error("Unexpected exit")
    }

    private fun isAccountNameUsed(name: String?, accounts: List<LegacyAccount>): Boolean {
        return accounts.any { it.profile.name == name }
    }

    private suspend fun discardUnpublishedAvatarImage(accountId: AccountId, imageUri: String?) {
        if (imageUri == null) return
        withContext(NonCancellable) {
            try {
                val stagedUri = imageUri.toKmpUri()
                val isPublished = withContext(Dispatchers.IO) {
                    val currentPath = currentAvatarImageUri(accountId)?.path?.let { File(it).canonicalPath }
                    val stagedPath = stagedUri.path?.let { File(it).canonicalPath }
                    currentPath == stagedPath
                }
                if (!isPublished) avatarImageRepository.discard(accountId, stagedUri)
            } catch (error: Exception) {
                // An unreadable commit result must not cause deletion of a possibly published image.
                logger.error(tag = TAG, throwable = error) { "Unable to discard unpublished imported avatar image." }
            }
        }
    }

    private fun currentAvatarImageUri(accountId: AccountId): KmpUri? {
        val avatar = accountManager.findById(accountId)?.profile?.avatar ?: return null
        return avatar.avatarImageUri?.takeIf { avatar.avatarType == AvatarTypeDto.IMAGE }?.toKmpUri()
    }

    private suspend fun ValidatedSettings.Account.decodeAvatarImage(accountId: AccountId): String? {
        val base64 = avatarImage
        return base64?.let { base64 ->
            val bytes = Base64.decode(base64, Base64.NO_WRAP)
            val tempFile = File(context.cacheDir, "avatar_import_$accountId")
            try {
                tempFile.writeBytes(bytes)
                val tempUri = Uri.fromFile(tempFile)
                val newUri = avatarImageRepository.update(accountId, tempUri.toKmpUri())
                newUri.toString()
            } catch (e: IOException) {
                logger.error(tag = TAG, throwable = e) { "Failed to decode avatar image." }
                null
            } finally {
                tempFile.delete()
            }
        }
    }
}
