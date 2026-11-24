package app.smallthings.email.core.preference.network

import app.smallthings.email.core.preference.FixedSettingsPolicy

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
import app.smallthings.email.core.preference.storage.getEnumOrDefault
import app.smallthings.email.core.preference.storage.putEnum

private const val TAG = "DefaultNetworkSettingsPreferenceManager"

class DefaultNetworkSettingsPreferenceManager(
    private val logger: Logger,
    private val storageProvider: StorageProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private var scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    preferenceChangeBroker: PreferenceChangeBroker,
) : NetworkSettingsPreferenceManager, PreferenceChangeSubscriber {

    init {
        preferenceChangeBroker.subscribe(this)
    }
    private val configState: MutableStateFlow<NetworkSettings> = MutableStateFlow(value = loadConfig())
    private val admissionLock = Any()
    private val writes = OrderedPreferenceWrites(scope, ioDispatcher)
    private val storage: Storage
        get() = storageProvider.storage

    override fun getConfig(): NetworkSettings = configState.value
    override fun getConfigFlow(): Flow<NetworkSettings> = configState

    override fun save(config: NetworkSettings) = synchronized(admissionLock) {
        val effective = FixedSettingsPolicy.normalize(config)
        configState.update { effective }
        writeConfig(effective)
    }

    private fun loadConfig(): NetworkSettings = NetworkSettings(
        backgroundOps = storage.getEnumOrDefault(
            NetworkSettingKey.BackgroundOperations.value,
            NETWORK_SETTINGS_DEFAULT_BACKGROUND_OPS,
        ),
    ).let { FixedSettingsPolicy.normalize(it) }

    private fun writeConfig(config: NetworkSettings) {
        logger.debug(TAG) { "writeConfig() called with: config = $config" }
        writes.enqueue {
            val storageEditor = storageProvider.createStorageEditor()
            storageEditor.putEnum(NetworkSettingKey.BackgroundOperations.value, config.backgroundOps)
            storageEditor.commit().also { commited ->
                logger.verbose(TAG) { "writeConfig: storageEditor.commit() resulted in: $commited" }
            }
        }
    }

    override fun receive(scope: PreferenceScope) {
        synchronized(admissionLock) {
            // The admitted value is newer than a reload from storage while its write is pending.
            if (writes.hasPendingWrites) return
            if (scope == PreferenceScope.ALL || scope == PreferenceScope.NETWORK) {
                configState.update { loadConfig() }
            }
        }
    }
}
