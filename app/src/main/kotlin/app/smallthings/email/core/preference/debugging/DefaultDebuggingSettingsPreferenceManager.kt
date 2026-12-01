package app.smallthings.email.core.preference.debugging

import app.smallthings.email.core.preference.FixedSettingsPolicy

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.logging.LoggingControl
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.logging.DebugLogConfigurator
import app.smallthings.email.core.preference.PreferenceChangeBroker
import app.smallthings.email.core.preference.PreferenceChangeSubscriber
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.PendingPreferenceWrites
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider

class DefaultDebuggingSettingsPreferenceManager(
    logger: Logger,
    storageProvider: StorageProvider,
    private val loggingControl: LoggingControl,
    private val debugLogConfigurator: DebugLogConfigurator,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private var scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    private val platformConfigProvider: PlatformConfigProvider,
    preferenceChangeBroker: PreferenceChangeBroker,
    private val writes: PendingPreferenceWrites = PendingPreferenceWrites(storageProvider, logger),
) : DebuggingSettingsPreferenceManager, PreferenceChangeSubscriber {

    private val configState: MutableStateFlow<DebuggingSettings> = MutableStateFlow(value = loadConfig().also(::applyLoggingConfig))
    private val policyKeys = FixedSettingsPolicy.storageValues(isDebugBuild = platformConfigProvider.isDebug).keys
    private val admissionLock = Any()

    init {
        preferenceChangeBroker.subscribe(this)
    }

    override fun getConfig(): DebuggingSettings = configState.value
    override fun getConfigFlow(): Flow<DebuggingSettings> = configState

    override fun save(config: DebuggingSettings) = synchronized(admissionLock) {
        admit(loadConfig(), config)
    }

    override fun saveChanges(previous: DebuggingSettings, next: DebuggingSettings) =
        synchronized(admissionLock) { admit(previous, next) }

    private fun admit(previous: DebuggingSettings, next: DebuggingSettings) {
        writes.admit(normalize(previous), normalize(next), ::encode, policyKeys)
        configState.value = loadConfig().also(::applyLoggingConfig)
        writes.scheduleFlush(scope, ioDispatcher)
    }

    private fun normalize(value: DebuggingSettings): DebuggingSettings = FixedSettingsPolicy.normalize(value, platformConfigProvider.isDebug)

    private fun encode(storageEditor: StorageEditor, config: DebuggingSettings) {
        storageEditor.putBoolean(DebugSettingKey.EnableDebugLogging.value, config.isDebugLoggingEnabled)
        storageEditor.putBoolean(DebugSettingKey.EnableSyncDebugLogging.value, config.isSyncLoggingEnabled)
        storageEditor.putBoolean(DebugSettingKey.EnableSensitiveLogging.value, config.isSensitiveLoggingEnabled)
    }

    private fun loadConfig(storage: Storage = writes.snapshot()): DebuggingSettings = DebuggingSettings(
        isDebugLoggingEnabled = storage.getBoolean(
            DebugSettingKey.EnableDebugLogging.value,
            platformConfigProvider.isDebug,
        ),
        isSyncLoggingEnabled = storage.getBoolean(
            DebugSettingKey.EnableSyncDebugLogging.value,
            DEBUGGING_SETTINGS_DEFAULT_IS_SYNC_LOGGING_ENABLED,
        ),
        isSensitiveLoggingEnabled = storage.getBoolean(
            key = DebugSettingKey.EnableSensitiveLogging.value,
            defValue = DEBUGGING_SETTINGS_DEFAULT_SENSITIVE_LOGGING_ENABLED,
        ),
    ).let { FixedSettingsPolicy.normalize(it, platformConfigProvider.isDebug) }

    private fun applyLoggingConfig(config: DebuggingSettings) {
        loggingControl.setEnabled(config.isDebugLoggingEnabled)
        debugLogConfigurator.updateSyncLogging(config.isSyncLoggingEnabled)
    }

    override fun receive(scope: PreferenceScope) {
        if (scope != PreferenceScope.ALL && scope != PreferenceScope.DEBUGGING) return
        writes.refreshCommitted()
        synchronized(admissionLock) {
            configState.value = loadConfig().also(::applyLoggingConfig)
        }
    }
}
