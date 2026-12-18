package app.smallthings.email.legacy.ui.settings.account

import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.legacy.ui.settings.general.SettingsSearchNative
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
import app.smallthings.email.core.android.account.Expunge
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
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
import app.smallthings.email.feature.notification.VibratePattern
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
        return when (AccountControls.get(key)) {
            Field.SyncRemote -> account.isSyncRemoteDeletions
            Field.Notify -> account.isNotifyNewMail
            Field.NotifySelf -> account.isNotifySelfNewMail
            Field.HideSignOnly -> account.isOpenPgpHideSignOnly
            Field.EncryptSubject -> account.isOpenPgpEncryptSubject
            Field.EncryptDrafts -> account.isOpenPgpEncryptAllDrafts
            Field.PreferEncrypt -> account.autocryptPreferEncryptMutual
            Field.UploadSent -> account.isUploadSentMessages
            Field.Subscribed -> account.isSubscribedFoldersOnly
            Field.ClientInfo -> account.isSendClientInfoEnabled
            Field.HideClient -> account.isHideUserAgent
            Field.HideZone -> account.isHideTimeZone
            else -> defValue
        }
    }

    override fun putBoolean(key: String, value: Boolean) {
        when (AccountControls.writable(key)) {
            Field.Notify -> updateValue { it.copy(isNotifyNewMail = value) }
            Field.NotifySelf -> updateValue { it.copy(isNotifySelfNewMail = value) }
            Field.HideSignOnly -> updateValue { it.copy(isOpenPgpHideSignOnly = value) }
            Field.EncryptSubject -> updateValue { it.copy(isOpenPgpEncryptSubject = value) }
            Field.EncryptDrafts -> updateValue { it.copy(isOpenPgpEncryptAllDrafts = value) }
            Field.PreferEncrypt -> updateValue { it.copy(autocryptPreferEncryptMutual = value) }
            Field.Subscribed -> updateSubscribedFoldersOnly(value)
            Field.ClientInfo -> updateValue { current ->
                val incoming = current.incomingServerSettings
                if (incoming.type != Protocols.IMAP) current else current.copy(
                    isSendClientInfoEnabled = value,
                    incomingServerSettings = incoming.copy(
                        extra = incoming.extra + (ImapStoreSettings.SEND_CLIENT_INFO to value.toString()),
                    ),
                )
            }
            Field.HideClient -> updateValue { it.copy(isHideUserAgent = value) }
            Field.HideZone -> updateValue { it.copy(isHideTimeZone = value) }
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
        return when (AccountControls.get(key)) {
            Field.Color -> account.profile.color
            else -> defValue
        }
    }

    override fun putInt(key: String?, value: Int) {
        when (AccountControls.writable(key)) {
            Field.Color -> setAccountColor(value)
            else -> return
        }

        saveSettingsInBackground()
    }

    override fun getLong(key: String?, defValue: Long): Long {
        return when (AccountControls.get(key)) {
            Field.PgpKey -> account.openPgpKey
            else -> defValue
        }
    }

    override fun putLong(key: String?, value: Long) {
        when (AccountControls.writable(key)) {
            Field.PgpKey -> updateValue { it.copy(openPgpKey = value) }
            else -> return
        }

        saveSettingsInBackground()
    }

    override fun getString(key: String, defValue: String?): String? {
        return when (AccountControls.get(key)) {
            Field.Description -> account.profile.name
            Field.Pictures -> account.showPictures.name
            Field.Interval -> account.automaticCheckIntervalMinutes.toString()
            Field.ExpungePolicy -> account.expungePolicy.name
            Field.PushLimit -> account.maxPushFolders.toString()
            Field.Quote -> account.quoteStyle.name
            Field.AutoFolder -> {
                if (account.importedAutoExpandFolder != null) FolderListPreference.PENDING_IMPORTED_FOLDER_VALUE
                else loadSpecialFolder(account.autoExpandFolderId, SpecialFolderSelection.MANUAL)
            }

            Field.Vibration -> account.notificationSettings.vibration.preferenceValue()
            Field.SearchLimit -> account.remoteSearchNumResults.toString()
            Field.Ringtone -> account.notificationSettings.ringtone.takeIf { account.notificationSettings.isRingEnabled }
            Field.Light -> account.notificationSettings.light.name
            else -> assignmentTypeForKey(key)?.let(::loadSpecialFolder) ?: defValue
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

        when (AccountControls.writable(key)) {
            Field.Description -> updateValue { it.copy(name = value, profile = it.profile.copy(name = value)) }
            Field.Pictures -> updateValue { it.copy(showPictures = ShowPictures.valueOf(value)) }
            Field.Interval -> {
                val newInterval = value.toInt()
                if (account.automaticCheckIntervalMinutes != newInterval) {
                    updateValue { it.copy(automaticCheckIntervalMinutes = newInterval) }
                    requestFollowUpAction(FollowUpAction.RESCHEDULE_MAIL_SYNC)
                }
            }

            Field.ExpungePolicy -> updateValue { it.copy(expungePolicy = Expunge.valueOf(value)) }
            Field.Quote -> updateValue { it.copy(quoteStyle = QuoteStyle.valueOf(value)) }
            Field.Vibration -> {
                val vibration = value.toNotificationVibration()
                updateNotificationValue { it.copy(vibration = vibration) }
            }
            Field.SearchLimit -> updateValue { it.copy(remoteSearchNumResults = value.toInt()) }
            Field.Ringtone -> setNotificationSound(value)
            Field.Light -> setNotificationLight(value)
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
    private fun saveSettings(): Int = synchronized(saveLock) {
        var appliedUpdates = emptyList<PendingUpdate>()
        accountManager.updateSync(accountId) { account ->
            appliedUpdates = pendingUpdates.toList()
            isApplyingChannelChanges = appliedUpdates.any { it.followUpAction == FollowUpAction.RECREATE_NOTIFICATION_CHANNEL }
            appliedUpdates.fold(account) { updatedAccount, update -> update.transform(updatedAccount) }
        }

        // Only remove the changes once they were saved
        repeat(appliedUpdates.size) { pendingUpdates.poll() }

        appliedUpdates.fold(0) { mask, update -> mask or (update.followUpAction?.bit ?: 0) }
    }

    private fun runFollowUpActions(mask: Int) {
        if (mask == 0) return
        for (effect in AccountControls.afterSave(mask)) {
            when (effect) {
                FollowUpAction.RECREATE_NOTIFICATION_CHANNEL -> {
                    notificationChannelManager.recreateMessagesNotificationChannel(accountId)
                    notificationController.restoreNewMailNotifications(listOf(accountId))
                }
                FollowUpAction.REFRESH_FOLDER_LIST -> messagingController.refreshFolderList(accountId)
                FollowUpAction.RESCHEDULE_MAIL_SYNC -> reschedule()
            }
        }
    }

    private fun reschedule() {
        if (accountManager.findById(accountId) == null) return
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

    private fun extractFolderId(preferenceValue: String): Long? {
        val folderValue = preferenceValue.substringAfter(FolderListPreference.FOLDER_VALUE_DELIMITER)
        return if (folderValue == FolderListPreference.NO_FOLDER_VALUE) null else folderValue.toLongOrNull()
    }

    private fun saveAutoSelectFolder(
        value: String,
        refreshTime: Long,
        displayed: SpecialFolderAssignment,
    ) {
        updateFolderSelection(refreshTime) { latest ->
            if (latest.autoExpandFolderId == displayed.folderId && latest.importedAutoExpandFolder == displayed.importedServerId) {
                latest.copy(autoExpandFolderId = extractFolderId(value), importedAutoExpandFolder = null)
            } else latest
        }
    }

    private fun saveSpecialFolderSelection(
        type: FolderType,
        preferenceValue: String,
        refreshTime: Long,
        displayed: SpecialFolderAssignment,
    ) {
        val specialFolder = extractFolderId(preferenceValue)

        val specialFolderSelection = if (preferenceValue.startsWith(FolderListPreference.AUTOMATIC_PREFIX)) {
            SpecialFolderSelection.AUTOMATIC
        } else {
            SpecialFolderSelection.MANUAL
        }

        val assignment = SpecialFolderAssignment(specialFolder, specialFolderSelection)
        updateFolderSelection(refreshTime) { latest ->
            if (latest.specialFolderAssignment(type) == displayed) latest.withSpecialFolderAssignment(type, assignment)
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

    private fun updateSubscribedFoldersOnly(value: Boolean) {
        if (account.isSubscribedFoldersOnly != value) {
            updateValue { it.copy(isSubscribedFoldersOnly = value) }
            requestFollowUpAction(FollowUpAction.REFRESH_FOLDER_LIST)
        }
    }
}

// The legacy preference value is independent of the Android notification channel's waveform.
private fun NotificationVibration.preferenceValue() = "$isEnabled|${pattern.name}|$repeatCount"

private fun String.toNotificationVibration(): NotificationVibration {
    val parts = split('|')
    return NotificationVibration(parts[0].toBoolean(), VibratePattern.valueOf(parts[1]), parts[2].toInt())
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

private enum class FollowUpAction(val bit: Int) {
    RECREATE_NOTIFICATION_CHANNEL(1), REFRESH_FOLDER_LIST(2), RESCHEDULE_MAIL_SYNC(4),
}

private enum class Field {
    SyncRemote, Notify, NotifySelf, HideSignOnly, EncryptSubject, EncryptDrafts, PreferEncrypt, UploadSent,
    Subscribed, ClientInfo, HideClient, HideZone, Color, PgpKey, Description, Pictures, Interval,
    ExpungePolicy, PushLimit, Quote, AutoFolder, Vibration, SearchLimit, Ringtone, Light,
}

// Trusted static descriptors only, never an account, key value or channel snapshot.
private object AccountControls {
    private val fields: Map<String, Field>
    private val writes = BooleanArray(Field.entries.size)
    private val effects: Array<Array<FollowUpAction>>

    init {
        val rows = SettingsSearchNative.accountV1(1).lineSequence().filter { it.isNotEmpty() }
            .map { it.split('\t') }.iterator()
        fields = Field.entries.associate { field ->
            val (key, editable) = rows.next()
            writes[field.ordinal] = editable.toBooleanStrict()
            key to field
        }
        check(fields.size == Field.entries.size)
        effects = Array(8) { mask ->
            val row = rows.next()
            check(row.first().toInt() == mask)
            row.drop(1).map { wire -> FollowUpAction.entries.single { it.bit == wire.toInt() } }.also { actions ->
                check(actions.distinct().size == actions.size && actions.sumOf { it.bit } == mask)
            }.toTypedArray()
        }
        check(!rows.hasNext())
    }

    fun get(key: String?) = key?.let { fields[it] }
    fun writable(key: String?) = key?.let { fields[it] }?.takeIf { writes[it.ordinal] }
    fun afterSave(mask: Int) = effects[mask]
}
