package app.smallthings.email.core.preference.network

import app.smallthings.email.core.preference.FixedSettingsPolicy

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
import app.smallthings.email.core.preference.storage.getEnumOrDefault
import app.smallthings.email.core.preference.storage.putEnum

class DefaultNetworkSettingsPreferenceManager(
    logger: Logger,
    storageProvider: StorageProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private var scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    preferenceChangeBroker: PreferenceChangeBroker,
    private val writes: PendingPreferenceWrites = PendingPreferenceWrites(storageProvider, logger),
) : NetworkSettingsPreferenceManager, PreferenceChangeSubscriber {

    private val configState: MutableStateFlow<NetworkSettings> = MutableStateFlow(value = loadConfig())
    private val policyKeys = FixedSettingsPolicy.storageValues(isDebugBuild = false).keys
    private val admissionLock = Any()

    init {
        preferenceChangeBroker.subscribe(this)
    }

    override fun getConfig(): NetworkSettings = configState.value
    override fun getConfigFlow(): Flow<NetworkSettings> = configState

    override fun save(config: NetworkSettings) = synchronized(admissionLock) {
        admit(loadConfig(), config)
    }

    override fun saveChanges(previous: NetworkSettings, next: NetworkSettings) =
        synchronized(admissionLock) { admit(previous, next) }

    private fun admit(previous: NetworkSettings, next: NetworkSettings) {
        writes.admit(normalize(previous), normalize(next), ::encode, policyKeys)
        configState.value = loadConfig()
        writes.scheduleFlush(scope, ioDispatcher)
    }

    private fun normalize(value: NetworkSettings): NetworkSettings = FixedSettingsPolicy.normalize(value).copy(
        remoteImageCacheSizeMiB = value.remoteImageCacheSizeMiB
            .takeIf { it in NETWORK_SETTINGS_REMOTE_IMAGE_CACHE_SIZES_MIB }
            ?: NETWORK_SETTINGS_DEFAULT_REMOTE_IMAGE_CACHE_SIZE_MIB,
    )

    private fun encode(storageEditor: StorageEditor, config: NetworkSettings) {
        for (key in StorageLimitKey.entries) {
            storageEditor.putInt(key.key, config.storageLimits.value(key))
        }
        storageEditor.putEnum(NetworkSettingKey.BackgroundOperations.value, config.backgroundOps)
        storageEditor.putInt(NetworkSettingKey.RemoteImageCacheSizeMiB.value, config.remoteImageCacheSizeMiB)
    }

    private fun loadConfig(storage: Storage = writes.snapshot()): NetworkSettings = NetworkSettings(
        storageLimits = StorageLimitKey.entries.fold(StorageLimits()) { limits, key ->
            val value = storage.getInt(key.key, key.defaultMiB)
            if (value in StorageLimits.CHOICES_MIB) limits.withValue(key, value) else limits
        },
        backgroundOps = storage.getEnumOrDefault(
            NetworkSettingKey.BackgroundOperations.value,
            NETWORK_SETTINGS_DEFAULT_BACKGROUND_OPS,
        ),
        remoteImageCacheSizeMiB = storage.getInt(
            NetworkSettingKey.RemoteImageCacheSizeMiB.value,
            NETWORK_SETTINGS_DEFAULT_REMOTE_IMAGE_CACHE_SIZE_MIB,
        ),
    ).let(::normalize)

    override fun receive(scope: PreferenceScope) {
        if (scope != PreferenceScope.ALL && scope != PreferenceScope.NETWORK) return
        writes.refreshCommitted()
        synchronized(admissionLock) {
            configState.value = loadConfig()
        }
    }
}
