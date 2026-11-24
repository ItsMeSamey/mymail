package app.smallthings.email.core.preference.privacy

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.preference.PreferenceChangeBroker
import app.smallthings.email.core.preference.PreferenceChangeSubscriber
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.OrderedPreferenceWrites
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider

private const val TAG = "DefaultPrivacySettingsPreferenceManager"

class DefaultPrivacySettingsPreferenceManager(
    private val logger: Logger,
    private val storageProvider: StorageProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private var scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    preferenceChangeBroker: PreferenceChangeBroker,
) : PrivacySettingsPreferenceManager, PreferenceChangeSubscriber {

    init {
        preferenceChangeBroker.subscribe(this)
    }
    private val configState: MutableStateFlow<PrivacySettings> = MutableStateFlow(value = loadConfig())
    private val admissionLock = Any()
    private val writes = OrderedPreferenceWrites(scope, ioDispatcher)
    private val storage: Storage
        get() = storageProvider.storage

    override fun getConfig(): PrivacySettings = configState.value
    override fun getConfigFlow(): Flow<PrivacySettings> = configState

    override fun save(config: PrivacySettings) = synchronized(admissionLock) {
        logger.debug(TAG) { "save() called with: config = $config" }
        configState.update { config }
        writeConfig(config)
    }

    private fun loadConfig(): PrivacySettings = PrivacySettings(
        isHideTimeZone = storage.getBoolean(
            key = PrivacySettingKey.HideTimeZone.value,
            defValue = PRIVACY_SETTINGS_DEFAULT_HIDE_TIME_ZONE,
        ),
        isHideUserAgent = storage.getBoolean(
            key = PrivacySettingKey.HideUserAgent.value,
            defValue = PRIVACY_SETTINGS_DEFAULT_HIDE_USER_AGENT,
        ),
        isIncognitoKeyboardEnabled = storage.getBoolean(
            key = PrivacySettingKey.IncognitoKeyboard.value,
            defValue = PRIVACY_SETTINGS_DEFAULT_INCOGNITO_KEYBOARD,
        ),
    )

    private fun writeConfig(config: PrivacySettings) {
        logger.debug(TAG) { "writeConfig() called with: config = $config" }
        writes.enqueue {
            val storageEditor = storageProvider.createStorageEditor()
            storageEditor.putBoolean(PrivacySettingKey.HideTimeZone.value, config.isHideTimeZone)
            storageEditor.putBoolean(PrivacySettingKey.HideUserAgent.value, config.isHideUserAgent)
            storageEditor.putBoolean(
                PrivacySettingKey.IncognitoKeyboard.value,
                config.isIncognitoKeyboardEnabled,
            )
            storageEditor.commit().also { commited ->
                logger.verbose(TAG) { "writeConfig: storageEditor.commit() resulted in: $commited" }
            }
        }
    }

    override fun receive(scope: PreferenceScope) {
        synchronized(admissionLock) {
            // The admitted value is newer than a reload from storage while its write is pending.
            if (writes.hasPendingWrites) return
            if (scope == PreferenceScope.ALL || scope == PreferenceScope.PRIVACY) {
                configState.update { loadConfig() }
            }
        }
    }
}
