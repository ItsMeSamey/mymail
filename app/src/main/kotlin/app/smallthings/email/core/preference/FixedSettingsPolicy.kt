package app.smallthings.email.core.preference

import app.smallthings.email.legacy.preferences.BackupPolicy
import app.smallthings.email.core.preference.debugging.DebuggingSettings
import app.smallthings.email.core.preference.debugging.DebugSettingKey
import app.smallthings.email.core.preference.network.NetworkSettingKey
import app.smallthings.email.core.preference.notification.NotificationSettingKey
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.network.NetworkSettings
import app.smallthings.email.core.preference.notification.NotificationPreference

/**
 * Product choices enforced below the UI, including imported and previously stored preferences.
 * Legacy wire keys remain readable and are written with the supported values.
 */
object FixedSettingsPolicy {
    // Backup v30 records individual direct toolbar shortcuts. Refile owns its supported actions in a submenu.
    internal val readerShortcutValues: Map<String, Boolean> get() = BackupPolicy.shortcuts

    // Same authoritative policy as storage and import, not a second set of
    // product defaults. The editor here is the journal's string recorder.
    internal fun record(editor: StorageEditor, key: String) {
        editor.putString(key, BackupPolicy.release.getValue(key))
    }

    private fun flag(key: NotificationSettingKey) = BackupPolicy.release.getValue(key.value).toBooleanStrict()

    fun normalize(settings: NetworkSettings): NetworkSettings = settings.copy(
        backgroundOps = BackgroundOps.valueOf(BackupPolicy.release.getValue(NetworkSettingKey.BackgroundOperations.value)),
    )

    fun normalize(settings: NotificationPreference): NotificationPreference = settings.copy(
        isQuietTimeEnabled = flag(NotificationSettingKey.QuietTimeEnabled),
        isNotificationDuringQuietTimeEnabled = flag(NotificationSettingKey.NotificationDuringQuietTimeEnabled),
        isSummaryDeleteActionEnabled = flag(NotificationSettingKey.IsSummaryDeleteActionEnabled),
        isShowContactPictureInNotification = flag(NotificationSettingKey.ShowContactPictureInNotification),
        lockScreenNotificationVisibility = LockScreenNotificationVisibility.valueOf(
            BackupPolicy.release.getValue(NotificationSettingKey.LockScreenNotificationVisibility.value),
        ),
    )

    fun normalize(settings: DebuggingSettings, isDebugBuild: Boolean): DebuggingSettings {
        val forced = storageValues(isDebugBuild)
        return settings.copy(
            isDebugLoggingEnabled = forced[DebugSettingKey.EnableDebugLogging.value]?.toBooleanStrict()
                ?: settings.isDebugLoggingEnabled,
            isSyncLoggingEnabled = forced[DebugSettingKey.EnableSyncDebugLogging.value]?.toBooleanStrict()
                ?: settings.isSyncLoggingEnabled,
            isSensitiveLoggingEnabled = forced.getValue(DebugSettingKey.EnableSensitiveLogging.value).toBooleanStrict(),
        )
    }

    /** String representation used by the existing storage and settings backup converters. */
    fun storageValues(isDebugBuild: Boolean): Map<String, String> =
        if (isDebugBuild) BackupPolicy.debug else BackupPolicy.release
}
