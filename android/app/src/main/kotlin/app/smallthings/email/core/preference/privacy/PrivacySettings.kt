package app.smallthings.email.core.preference.privacy

import app.smallthings.email.core.preference.PendingPreferenceWrites
import app.smallthings.email.core.preference.PreferenceChangeBroker
import app.smallthings.email.core.preference.PreferenceChangeSubscriber
import app.smallthings.email.core.preference.PreferenceManager
import app.smallthings.email.core.preference.PreferencePort
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import net.thunderbird.components.core.logging.Logger

const val PRIVACY_SETTINGS_DEFAULT_HIDE_TIME_ZONE = false
const val PRIVACY_SETTINGS_DEFAULT_HIDE_USER_AGENT = false
const val PRIVACY_SETTINGS_DEFAULT_INCOGNITO_KEYBOARD = false

data class PrivacySettings(
    val isHideTimeZone: Boolean = PRIVACY_SETTINGS_DEFAULT_HIDE_TIME_ZONE,
    val isHideUserAgent: Boolean = PRIVACY_SETTINGS_DEFAULT_HIDE_USER_AGENT,
    val isIncognitoKeyboardEnabled: Boolean = PRIVACY_SETTINGS_DEFAULT_INCOGNITO_KEYBOARD,
)

class DefaultPrivacySettingsPreferenceManager(
    logger: Logger,
    storageProvider: StorageProvider,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    preferenceChangeBroker: PreferenceChangeBroker,
    private val writes: PendingPreferenceWrites = PendingPreferenceWrites(storageProvider, logger),
) : PrivacySettingsPreferenceManager, PreferenceChangeSubscriber {

    private val configState: MutableStateFlow<PrivacySettings> = MutableStateFlow(value = loadConfig())

    private val port = PreferencePort(
        PreferenceScope.PRIVACY, writes, scope, ioDispatcher,
        configState, ::loadConfig, ::encode,
    )

    init { preferenceChangeBroker.subscribe(this) }

    override fun getConfig(): PrivacySettings = configState.value
    override fun getConfigFlow(): Flow<PrivacySettings> = configState

    override fun save(config: PrivacySettings) = port.save(config)
    override fun saveChanges(previous: PrivacySettings, next: PrivacySettings) = port.saveChanges(previous, next)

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

    override fun receive(scope: PreferenceScope) = port.receive(scope)
}

enum class PrivacySettingKey(val value: String) {

    HideTimeZone("hideTimeZone"),
    HideUserAgent("hideUserAgent"),
    IncognitoKeyboard("incognitoKeyboard"),
}

interface PrivacySettingsPreferenceManager : PreferenceManager<PrivacySettings>
