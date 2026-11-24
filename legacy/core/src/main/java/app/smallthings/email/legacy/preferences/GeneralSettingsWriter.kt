package app.smallthings.email.legacy.preferences

import app.smallthings.email.core.preference.FixedSettingsPolicy
import app.smallthings.email.core.preference.PreferenceChangePublisher
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingKey
import app.smallthings.email.core.preference.display.coreSettings.withDisplayCoreWrite
import app.smallthings.email.core.preference.getPreferenceScope
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.feature.account.storage.legacy.LegacyAccountStorageHandler
import app.smallthings.email.legacy.logging.Log

private const val TAG = "GeneralSettingsWriter"

internal class GeneralSettingsWriter(
    private val storageProvider: StorageProvider,
    private val generalSettingsManager: DefaultGeneralSettingsManager,
    private val changePublisher: PreferenceChangePublisher,
) {
    fun write(settings: InternalSettingsMap): Boolean {
        // Convert general settings to the string representation used in preference storage
        val stringSettings = GeneralSettingsDescriptions.convert(settings)

        val editor = storageProvider.createStorageEditor()

        // StorageEditor merges individual keys. Omitted backup properties must retain current edits.
        val policy = FixedSettingsPolicy.storageValues(generalSettingsManager.getConfig().platformConfigProvider.isDebug)
        val changes = stringSettings + policy
        val importedDisplay = DisplayCoreSettingKey.entries.filterTo(mutableSetOf()) { it.value in stringSettings }
        for ((key, value) in changes) {
            editor.putStringWithLogging(
                key,
                value,
                generalSettingsManager.getConfig().debugging.isDebugLoggingEnabled,
                generalSettingsManager.getConfig().debugging.isSensitiveLoggingEnabled,
            )
        }

        // The legacy asynchronous writer snapshots and commits under this same manager monitor.
        // Reload imported legacy values before a queued sort change can save its font settings.
        val committed = synchronized(generalSettingsManager) {
            val success = storageProvider.withDisplayCoreWrite {
                editor.commit().also { saved ->
                    if (saved && importedDisplay.isNotEmpty()) {
                        generalSettingsManager.reloadImportedDisplay(importedDisplay)
                    }
                }
            }
            if (success) generalSettingsManager.loadSettings()
            success
        }
        return if (committed) {
            Log.v(TAG, "Committed general settings to the preference storage.")

            changes.keys.map(::getPreferenceScope).distinct().forEach(changePublisher::publish)

            true
        } else {
            Log.v(TAG, "Failed to commit general settings to the preference storage")
            false
        }
    }
}

/**
 * Write to a [StorageEditor] while logging what is written if debug logging is enabled.
 */
internal fun StorageEditor.putStringWithLogging(
    key: String,
    value: String?,
    isDebugLoggingEnabled: Boolean,
    isSensitiveDebugLoggingEnabled: Boolean,
) {
    if (isDebugLoggingEnabled) {
        var outputValue = value
        if (!isSensitiveDebugLoggingEnabled &&
            (
                key.endsWith("." + LegacyAccountStorageHandler.OUTGOING_SERVER_SETTINGS_KEY) ||
                    key.endsWith("." + LegacyAccountStorageHandler.INCOMING_SERVER_SETTINGS_KEY)
                )
        ) {
            outputValue = "*sensitive*"
        }

        Log.v(TAG, "Setting %s=%s", key, outputValue)
    }

    putString(key, value)
}
