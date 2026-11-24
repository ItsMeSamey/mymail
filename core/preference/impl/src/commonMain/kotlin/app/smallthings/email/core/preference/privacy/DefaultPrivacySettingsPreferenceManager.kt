package app.smallthings.email.core.preference.privacy

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.preference.PreferenceChangeBroker
import app.smallthings.email.core.preference.PreferenceChangeSubscriber
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.PendingPreferenceWrites
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider

class DefaultPrivacySettingsPreferenceManager(
    logger: Logger,
    storageProvider: StorageProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private var scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    preferenceChangeBroker: PreferenceChangeBroker,
    private val writes: PendingPreferenceWrites = PendingPreferenceWrites(storageProvider, logger),
) : PrivacySettingsPreferenceManager, PreferenceChangeSubscriber {

    private val configState: MutableStateFlow<PrivacySettings> = MutableStateFlow(value = loadConfig())
    private val admissionLock = Any()

    init {
        preferenceChangeBroker.subscribe(this)
    }

    override fun getConfig(): PrivacySettings = configState.value
    override fun getConfigFlow(): Flow<PrivacySettings> = configState

    override fun save(config: PrivacySettings) = synchronized(admissionLock) {
        admit(loadConfig(), config)
    }

    override fun saveChanges(previous: PrivacySettings, next: PrivacySettings) =
        synchronized(admissionLock) { admit(previous, next) }

    private fun admit(previous: PrivacySettings, next: PrivacySettings) {
        writes.admit(previous, next, ::encode, emptySet())
        configState.value = loadConfig()
        writes.scheduleFlush(scope, ioDispatcher)
    }

    private fun encode(storageEditor: StorageEditor, config: PrivacySettings) {
        storageEditor.putBoolean(PrivacySettingKey.HideTimeZone.value, config.isHideTimeZone)
        storageEditor.putBoolean(PrivacySettingKey.HideUserAgent.value, config.isHideUserAgent)
        storageEditor.putBoolean(
            PrivacySettingKey.IncognitoKeyboard.value,
            config.isIncognitoKeyboardEnabled,
        )
    }

    private fun loadConfig(storage: Storage = writes.snapshot()): PrivacySettings = PrivacySettings(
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

    override fun receive(scope: PreferenceScope) {
        if (scope != PreferenceScope.ALL && scope != PreferenceScope.PRIVACY) return
        writes.refreshCommitted()
        synchronized(admissionLock) {
            configState.value = loadConfig()
        }
    }
}
