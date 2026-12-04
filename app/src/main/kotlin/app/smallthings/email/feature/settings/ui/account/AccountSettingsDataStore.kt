package app.smallthings.email.legacy.ui.settings.account

import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings
import androidx.preference.PreferenceDataStore
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.job.LegacyMailJobManager
import app.smallthings.email.legacy.notification.NotificationChannelManager
import app.smallthings.email.legacy.notification.NotificationController
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.android.account.AccountOverviewChoice
import app.smallthings.email.core.android.account.AccountOverviewChoiceField
import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.android.account.Expunge
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.MessageFormat
import app.smallthings.email.core.android.account.QuoteStyle
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.legacy.mailstore.SpecialFolderAssignment
import app.smallthings.email.legacy.mailstore.specialFolderAssignment
import app.smallthings.email.legacy.mailstore.withSpecialFolderAssignment
import app.smallthings.email.feature.notification.NotificationLight
import app.smallthings.email.feature.notification.NotificationSettings
import app.smallthings.email.feature.notification.NotificationVibration
import org.koin.core.error.InstanceCreationException

private const val TAG = "AccountSettingsDataStore"

class AccountSettingsDataStore(
    private val accountManager: LegacyAccountManager,
    private val executorService: ExecutorService,
    private var account: LegacyAccount,
    private val jobManager: Lazy<LegacyMailJobManager>,
    private val notificationChannelManager: NotificationChannelManager,
    private val notificationController: NotificationController,
    private val messagingController: MessagingController,
    private val logger: Logger,
    private val saveImmediately: Boolean = false,
) : PreferenceDataStore() {
    private val accountId = account.id

    /**
     * Changes made on the account settings screen that still need to be saved.
     *
     * [account] is only used to display the current values. When saving, these changes are applied to the latest
     * stored account, so changes made elsewhere in the meantime (e.g. OAuth state, OpenPGP provider, special folders,
     * notification channel version) are not overwritten. Changes are only removed after they were saved, so a failed
     * save is retried with the next one. Follow-up actions are queued after their change, so they only run once that
     * change was saved.
     */
    private val pendingUpdates = ConcurrentLinkedQueue<PendingUpdate>()
    private val saveLock = Any()
    private var channelSnapshot: ChannelSnapshot? = null
    @Volatile private var isApplyingChannelChanges = false

    /** Retained overview preferences reflect other account edits and keep their own unsaved edits. */
    internal fun bindOverview(latest: LegacyAccount): LegacyAccount {
        require(latest.id == accountId)
        account = pendingUpdates.fold(latest) { current, edit -> edit.transform(current) }
        return account
    }

    /** Android owns the current channel. Rebind without turning an OS read into an app edit. */
    fun bindNotificationChannel(account: LegacyAccount, settings: NotificationSettings?): NotificationSettings {
        if (account.id != accountId || isApplyingChannelChanges ||
            pendingUpdates.any { it.followUpAction == FollowUpAction.RECREATE_NOTIFICATION_CHANNEL }
        ) {
            return this.account.notificationSettings
        }
        channelSnapshot = settings?.let { ChannelSnapshot(
            account.messagesNotificationChannelVersion, account.notificationSettings, it,
        ) }
        val effective = settings ?: account.notificationSettings
        this.account = this.account.copy(notificationSettings = effective)
        return effective
    }

    override fun getBoolean(key: String, defValue: Boolean): Boolean {
        return when (key) {
            "mark_message_as_read_on_view" -> true
            "mark_message_as_read_on_delete" -> account.isMarkMessageAsReadOnDelete
            "account_sync_remote_deletetions" -> account.isSyncRemoteDeletions
            "always_show_cc_bcc" -> account.isAlwaysShowCcBcc
            "message_read_receipt" -> account.isMessageReadReceipt
            "default_quoted_text_shown" -> account.isDefaultQuotedTextShown
            "reply_after_quote" -> false
            "strip_signature" -> account.isStripSignature
            "account_notify" -> account.isNotifyNewMail
            "account_notify_self" -> account.isNotifySelfNewMail
            "account_notify_contacts_mail_only" -> account.isNotifyContactsMailOnly
            "account_notify_sync" -> account.isNotifySync
            "openpgp_hide_sign_only" -> account.isOpenPgpHideSignOnly
            "openpgp_encrypt_subject" -> account.isOpenPgpEncryptSubject
            "openpgp_encrypt_all_drafts" -> account.isOpenPgpEncryptAllDrafts
            "autocrypt_prefer_encrypt" -> account.autocryptPreferEncryptMutual
            "upload_sent_messages" -> account.isUploadSentMessages
            "ignore_chat_messages" -> account.isIgnoreChatMessages
            "subscribed_folders_only" -> account.isSubscribedFoldersOnly
            "send_client_info" -> account.isSendClientInfoEnabled
            "account_hide_mail_client" -> account.isHideUserAgent
            "account_hide_timezone" -> account.isHideTimeZone
            else -> defValue
        }
    }

    override fun putBoolean(key: String, value: Boolean) {
        when (key) {
            "mark_message_as_read_on_delete" -> updateValue { it.copy(isMarkMessageAsReadOnDelete = value) }
            "account_sync_remote_deletetions" -> updateValue { it.copy(isSyncRemoteDeletions = value) }
            "always_show_cc_bcc" -> updateValue { it.copy(isAlwaysShowCcBcc = value) }
            "message_read_receipt" -> updateValue { it.copy(isMessageReadReceipt = value) }
            "default_quoted_text_shown" -> updateValue { it.copy(isDefaultQuotedTextShown = value) }
            "strip_signature" -> updateValue { it.copy(isStripSignature = value) }
            "account_notify" -> updateValue { it.copy(isNotifyNewMail = value) }
            "account_notify_self" -> updateValue { it.copy(isNotifySelfNewMail = value) }
            "account_notify_contacts_mail_only" -> updateValue { it.copy(isNotifyContactsMailOnly = value) }
            "account_notify_sync" -> updateValue { it.copy(isNotifySync = value) }
            "openpgp_hide_sign_only" -> updateValue { it.copy(isOpenPgpHideSignOnly = value) }
            "openpgp_encrypt_subject" -> updateValue { it.copy(isOpenPgpEncryptSubject = value) }
            "openpgp_encrypt_all_drafts" -> updateValue { it.copy(isOpenPgpEncryptAllDrafts = value) }
            "autocrypt_prefer_encrypt" -> updateValue { it.copy(autocryptPreferEncryptMutual = value) }
            "upload_sent_messages" -> updateValue { it.copy(isUploadSentMessages = value) }
            "ignore_chat_messages" -> updateValue { it.copy(isIgnoreChatMessages = value) }
            "subscribed_folders_only" -> updateSubscribedFoldersOnly(value)
            "send_client_info" -> updateValue { current ->
                val incoming = current.incomingServerSettings
                if (incoming.type != Protocols.IMAP) current else current.copy(
                    isSendClientInfoEnabled = value,
                    incomingServerSettings = incoming.copy(
                        extra = incoming.extra + (ImapStoreSettings.SEND_CLIENT_INFO to value.toString()),
                    ),
                )
            }
            "account_hide_mail_client" -> updateValue { it.copy(isHideUserAgent = value) }
            "account_hide_timezone" -> updateValue { it.copy(isHideTimeZone = value) }
            else -> return
        }

        saveSettingsInBackground()
    }

    private fun updateValue(update: (LegacyAccount) -> LegacyAccount) {
        account = update(account)
        pendingUpdates.add(PendingUpdate(update))
    }

    private fun requestFollowUpAction(action: FollowUpAction) {
        pendingUpdates.add(PendingUpdate(transform = { it }, followUpAction = action))
    }

    override fun getInt(key: String?, defValue: Int): Int {
        return when (key) {
            "chip_color" -> account.profile.color
            else -> defValue
        }
    }

    override fun putInt(key: String?, value: Int) {
        when (key) {
            "chip_color" -> setAccountColor(value)
            else -> return
        }

        saveSettingsInBackground()
    }

    override fun getLong(key: String?, defValue: Long): Long {
        return when (key) {
            "openpgp_key" -> account.openPgpKey
            else -> defValue
        }
    }

    override fun putLong(key: String?, value: Long) {
        when (key) {
            "openpgp_key" -> updateValue { it.copy(openPgpKey = value) }
            else -> return
        }

        saveSettingsInBackground()
    }

    override fun getString(key: String, defValue: String?): String? {
        return when (key) {
            "account_description" -> account.profile.name
            "show_pictures_enum" -> account.showPictures.name
            "account_display_count" -> account.displayCount.toString()
            "account_message_age" -> account.maximumPolledMessageAge.toString()
            "account_autodownload_size" -> account.maximumAutoDownloadMessageSize.toString()
            "account_check_frequency" -> account.automaticCheckIntervalMinutes.toString()
            "delete_policy" -> account.deletePolicy.name
            "expunge_policy" -> account.expungePolicy.name
            "max_push_folders" -> account.maxPushFolders.toString()
            "idle_refresh_period" -> account.idleRefreshMinutes.toString()
            "message_format" -> account.messageFormat.name
            "quote_style" -> account.quoteStyle.name
            "account_quote_prefix" -> account.quotePrefix.orEmpty()
            "auto_select_folder" -> {
                if (account.importedAutoExpandFolder != null) FolderListPreference.PENDING_IMPORTED_FOLDER_VALUE
                else loadSpecialFolder(account.autoExpandFolderId, SpecialFolderSelection.MANUAL)
            }

            "archive_folder" -> loadSpecialFolder(FolderType.ARCHIVE)
            "drafts_folder" -> loadSpecialFolder(FolderType.DRAFTS)
            "sent_folder" -> loadSpecialFolder(FolderType.SENT)
            "spam_folder" -> loadSpecialFolder(FolderType.SPAM)
            "trash_folder" -> loadSpecialFolder(FolderType.TRASH)
            "account_combined_vibration" -> getCombinedVibrationValue()
            "account_remote_search_num_results" -> account.remoteSearchNumResults.toString()
            "account_ringtone" -> account.notificationSettings.ringtone.takeIf { account.notificationSettings.isRingEnabled }
            "notification_light" -> account.notificationSettings.light.name
            else -> defValue
        }
    }

    internal fun setFolderChoice(role: FolderType?, value: String, refreshTime: Long, displayed: SpecialFolderAssignment): LegacyAccount {
        if (value == FolderListPreference.PENDING_IMPORTED_FOLDER_VALUE) return account
        if (role == null) saveAutoSelectFolder(value, refreshTime, displayed)
        else saveSpecialFolderSelection(role, value, refreshTime, displayed)
        saveSettingsInBackground()
        return account
    }

    override fun putString(key: String, value: String?) {
        if (value == null) return

        when (key) {
            "account_description" -> updateValue { it.copy(name = value, profile = it.profile.copy(name = value)) }
            "show_pictures_enum" -> updateValue { it.copy(showPictures = ShowPictures.valueOf(value)) }
            "account_display_count" -> updateValue { it.copy(displayCount = value.toInt()) }
            "account_message_age" -> updateValue { it.copy(maximumPolledMessageAge = value.toInt()) }
            "account_autodownload_size" -> updateValue { it.copy(maximumAutoDownloadMessageSize = value.toInt()) }
            "account_check_frequency" -> {
                val newInterval = value.toInt()
                if (account.automaticCheckIntervalMinutes != newInterval) {
                    updateValue { it.copy(automaticCheckIntervalMinutes = newInterval) }
                    requestFollowUpAction(FollowUpAction.RESCHEDULE_MAIL_SYNC)
                }
            }

            "delete_policy" -> updateValue { it.copy(deletePolicy = DeletePolicy.valueOf(value)) }
            "expunge_policy" -> updateValue { it.copy(expungePolicy = Expunge.valueOf(value)) }
            "max_push_folders" -> updateValue { it.copy(maxPushFolders = value.toInt()) }
            "idle_refresh_period" -> updateValue { it.copy(idleRefreshMinutes = value.toInt()) }
            "message_format" -> updateValue { it.copy(messageFormat = MessageFormat.valueOf(value)) }
            "quote_style" -> updateValue { it.copy(quoteStyle = QuoteStyle.valueOf(value)) }
            "account_quote_prefix" -> updateValue { it.copy(quotePrefix = value) }
            "auto_select_folder" -> {
                if (value == FolderListPreference.PENDING_IMPORTED_FOLDER_VALUE) return
                saveAutoSelectFolder(value)
            }
            "archive_folder" -> saveSpecialFolderSelection(FolderType.ARCHIVE, value)
            "drafts_folder" -> saveSpecialFolderSelection(FolderType.DRAFTS, value)
            "sent_folder" -> saveSpecialFolderSelection(FolderType.SENT, value)
            "spam_folder" -> saveSpecialFolderSelection(FolderType.SPAM, value)
            "trash_folder" -> saveSpecialFolderSelection(FolderType.TRASH, value)
            "account_combined_vibration" -> setCombinedVibrationValue(value)
            "account_remote_search_num_results" -> updateValue { it.copy(remoteSearchNumResults = value.toInt()) }
            "account_ringtone" -> setNotificationSound(value)
            "notification_light" -> setNotificationLight(value)
            else -> return
        }

        saveSettingsInBackground()
    }

    private fun setAccountColor(color: Int) {
        if (color != account.profile.color) {
            updateValue { it.copy(profile = it.profile.copy(color = color)) }

            if (account.notificationSettings.light == NotificationLight.AccountColor) {
                requestFollowUpAction(FollowUpAction.RECREATE_NOTIFICATION_CHANNEL)
            }
        }
    }

    private fun setNotificationSound(value: String) {
        val ringtone = value.takeIf { it.isNotEmpty() }
        val notificationSettings = account.notificationSettings
        if (notificationSettings.isRingEnabled != (ringtone != null) || notificationSettings.ringtone != ringtone) {
            updateNotificationValue { it.copy(isRingEnabled = ringtone != null, ringtone = ringtone) }
        }
    }

    private fun setNotificationLight(value: String) {
        val light = NotificationLight.valueOf(value)
        if (light != account.notificationSettings.light) {
            updateNotificationValue { it.copy(light = light) }
        }
    }

    private fun updateNotificationValue(update: (NotificationSettings) -> NotificationSettings) {
        val snapshot = channelSnapshot
        updateValue { current ->
            val settings = current.notificationSettings
            val baseline = snapshot?.takeIf {
                current.messagesNotificationChannelVersion == it.channelVersion && settings == it.stored
            }?.effective ?: settings
            current.copy(notificationSettings = update(baseline))
        }
        requestFollowUpAction(FollowUpAction.RECREATE_NOTIFICATION_CHANNEL)
    }

    @Suppress("TooGenericExceptionCaught")
    internal fun saveOverviewChoiceInBackground(
        field: AccountOverviewChoiceField,
        displayed: AccountOverviewChoice,
        value: String,
        complete: (OverviewChoiceSaveResult) -> Unit,
    ) {
        // A committed wheel gesture owns its save even if the settings view is closed before it runs.
        val save = Runnable {
            val result = try {
                if (accountManager.saveOverviewChoiceSync(accountId, field, displayed, value)) {
                    OverviewChoiceSaveResult.SAVED
                } else {
                    OverviewChoiceSaveResult.STALE
                }
            } catch (_: CancellationException) {
                OverviewChoiceSaveResult.CANCELLED
            } catch (error: Exception) {
                logger.error(tag = TAG, throwable = error) { "Failed to save an account overview choice" }
                OverviewChoiceSaveResult.FAILED
            }
            complete(result)
        }
        if (saveImmediately) {
            save.run()
        } else {
            try {
                executorService.execute(save)
            } catch (error: RejectedExecutionException) {
                logger.error(tag = TAG, throwable = error) { "Could not enqueue an account overview choice" }
                complete(OverviewChoiceSaveResult.FAILED)
            }
        }
    }

    fun saveSettingsInBackground() {
        if (saveImmediately) {
            try {
                runFollowUpActions(saveSettings())
            } finally {
                isApplyingChannelChanges = false
            }
            return
        }
        executorService.execute {
            @Suppress("TooGenericExceptionCaught")
            try {
                // Save first, so the follow-up actions read the updated settings
                val followUpActions = saveSettings()
                runFollowUpActions(followUpActions)
            } catch (e: Exception) {
                // A failed write keeps its pending changes and actions for the next save.
                logger.error(tag = TAG, throwable = e) { "Failed to save account settings for accountId" }
            } finally {
                isApplyingChannelChanges = false
            }
        }
    }

    /**
     * Saves the pending changes and returns the follow-up actions of the saved changes.
     */
    private fun saveSettings(): Set<FollowUpAction> = synchronized(saveLock) {
        var appliedUpdates = emptyList<PendingUpdate>()
        accountManager.updateSync(accountId) { account ->
            appliedUpdates = pendingUpdates.toList()
            isApplyingChannelChanges = appliedUpdates.any { it.followUpAction == FollowUpAction.RECREATE_NOTIFICATION_CHANNEL }
            appliedUpdates.fold(account) { updatedAccount, update -> update.transform(updatedAccount) }
        }

        // Only remove the changes once they were saved
        repeat(appliedUpdates.size) { pendingUpdates.poll() }

        appliedUpdates.mapNotNullTo(mutableSetOf()) { it.followUpAction }
    }

    private fun runFollowUpActions(actions: Set<FollowUpAction>) {
        if (FollowUpAction.RECREATE_NOTIFICATION_CHANNEL in actions) {
            notificationChannelManager.recreateMessagesNotificationChannel(accountId)
            notificationController.restoreNewMailNotifications(listOf(accountId))
        }

        if (FollowUpAction.REFRESH_FOLDER_LIST in actions) {
            messagingController.refreshFolderList(accountId)
        }

        if (FollowUpAction.RESCHEDULE_MAIL_SYNC in actions && accountManager.findById(accountId) != null) {
            @Suppress("TooGenericExceptionCaught")
            val scheduler = try {
                jobManager.value
            } catch (error: Exception) {
                // Persistence succeeded. Retry only this action if resolving its scheduler failed.
                // Koin can wrap cancellation in one or more instance creation exceptions.
                val cause = generateSequence<Throwable>(error) { (it as? InstanceCreationException)?.cause }.last()
                if (cause !is CancellationException) {
                    requestFollowUpAction(FollowUpAction.RESCHEDULE_MAIL_SYNC)
                }
                throw error
            }
            // Resolving the scheduler can take time. Use the latest account after it returns.
            accountManager.findById(accountId)?.let { scheduler.scheduleMailSync(it) }
        }
    }

    private fun extractFolderId(preferenceValue: String): Long? {
        val folderValue = preferenceValue.substringAfter(FolderListPreference.FOLDER_VALUE_DELIMITER)
        return if (folderValue == FolderListPreference.NO_FOLDER_VALUE) null else folderValue.toLongOrNull()
    }

    private fun saveAutoSelectFolder(
        value: String,
        refreshTime: Long = account.lastFolderListRefreshTime,
        displayed: SpecialFolderAssignment? = null,
    ) {
        updateFolderSelection(refreshTime) { latest ->
            if (displayed == null || latest.autoExpandFolderId == displayed.folderId && latest.importedAutoExpandFolder == displayed.importedServerId) {
                latest.copy(autoExpandFolderId = extractFolderId(value), importedAutoExpandFolder = null)
            } else latest
        }
    }

    private fun saveSpecialFolderSelection(
        type: FolderType,
        preferenceValue: String,
        refreshTime: Long = account.lastFolderListRefreshTime,
        displayed: SpecialFolderAssignment? = null,
    ) {
        if (preferenceValue == FolderListPreference.PENDING_IMPORTED_FOLDER_VALUE) return
        val specialFolder = extractFolderId(preferenceValue)

        val specialFolderSelection = if (preferenceValue.startsWith(FolderListPreference.AUTOMATIC_PREFIX)) {
            SpecialFolderSelection.AUTOMATIC
        } else {
            SpecialFolderSelection.MANUAL
        }

        val assignment = SpecialFolderAssignment(specialFolder, specialFolderSelection)
        updateFolderSelection(refreshTime) { latest ->
            if (displayed == null || latest.specialFolderAssignment(type) == displayed) latest.withSpecialFolderAssignment(type, assignment)
            else latest
        }
    }

    private fun updateFolderSelection(observedRefresh: Long, update: (LegacyAccount) -> LegacyAccount) {
        updateValue { latest ->
            if (latest.lastFolderListRefreshTime == observedRefresh) update(latest) else latest
        }
    }

    private fun loadSpecialFolder(type: FolderType): String {
        val assignment = account.specialFolderAssignment(type)
        if (assignment.importedServerId != null) return FolderListPreference.PENDING_IMPORTED_FOLDER_VALUE
        return loadSpecialFolder(assignment.folderId, assignment.selection)
    }

    private fun loadSpecialFolder(specialFolderId: Long?, specialFolderSelection: SpecialFolderSelection): String {
        val prefix = when (specialFolderSelection) {
            SpecialFolderSelection.AUTOMATIC -> FolderListPreference.AUTOMATIC_PREFIX
            SpecialFolderSelection.MANUAL -> FolderListPreference.MANUAL_PREFIX
        }

        return prefix + (specialFolderId?.toString() ?: FolderListPreference.NO_FOLDER_VALUE)
    }

    private fun getCombinedVibrationValue(): String {
        return with(account.notificationSettings.vibration) {
            VibrationPreference.encode(
                isVibrationEnabled = isEnabled,
                vibratePattern = pattern,
                vibrationTimes = repeatCount,
            )
        }
    }

    private fun setCombinedVibrationValue(value: String) {
        val (isVibrationEnabled, vibrationPattern, vibrationTimes) = VibrationPreference.decode(value)
        updateNotificationValue {
            it.copy(vibration = NotificationVibration(isVibrationEnabled, vibrationPattern, vibrationTimes))
        }
    }

    private fun updateSubscribedFoldersOnly(value: Boolean) {
        if (account.isSubscribedFoldersOnly != value) {
            updateValue { it.copy(isSubscribedFoldersOnly = value) }
            requestFollowUpAction(FollowUpAction.REFRESH_FOLDER_LIST)
        }
    }
}

internal enum class OverviewChoiceSaveResult {
    SAVED,
    STALE,
    FAILED,
    CANCELLED,
}

private data class ChannelSnapshot(
    val channelVersion: Int,
    val stored: NotificationSettings,
    val effective: NotificationSettings,
)

private class PendingUpdate(
    val transform: (LegacyAccount) -> LegacyAccount,
    val followUpAction: FollowUpAction? = null,
)

private enum class FollowUpAction {
    RECREATE_NOTIFICATION_CHANNEL,
    REFRESH_FOLDER_LIST,
    RESCHEDULE_MAIL_SYNC,
}
