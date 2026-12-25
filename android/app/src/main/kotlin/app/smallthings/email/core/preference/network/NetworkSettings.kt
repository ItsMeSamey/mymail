package app.smallthings.email.core.preference.network

import app.smallthings.email.core.preference.BackgroundOps
import app.smallthings.email.core.preference.FixedSettingsPolicy
import app.smallthings.email.core.preference.LiveSettings
import app.smallthings.email.core.preference.PendingPreferenceWrites
import app.smallthings.email.core.preference.PreferenceChangeBroker
import app.smallthings.email.core.preference.PreferenceChangeSubscriber
import app.smallthings.email.core.preference.PreferenceManager
import app.smallthings.email.core.preference.PreferencePort
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.core.preference.storage.getEnumOrDefault
import app.smallthings.email.core.preference.storage.putEnum
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import net.thunderbird.components.core.logging.Logger

val NETWORK_SETTINGS_DEFAULT_BACKGROUND_OPS = BackgroundOps.ALWAYS

const val NETWORK_SETTINGS_DEFAULT_REMOTE_IMAGE_CACHE_SIZE_MIB = 64
val NETWORK_SETTINGS_REMOTE_IMAGE_CACHE_SIZES_MIB = LiveSettings.images

data class NetworkSettings(
    val backgroundOps: BackgroundOps = NETWORK_SETTINGS_DEFAULT_BACKGROUND_OPS,
    val remoteImageCacheSizeMiB: Int = NETWORK_SETTINGS_DEFAULT_REMOTE_IMAGE_CACHE_SIZE_MIB,
    val storageLimits: StorageLimits = StorageLimits(),
)

class DefaultNetworkSettingsPreferenceManager(
    logger: Logger,
    storageProvider: StorageProvider,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    preferenceChangeBroker: PreferenceChangeBroker,
    private val writes: PendingPreferenceWrites = PendingPreferenceWrites(storageProvider, logger),
) : NetworkSettingsPreferenceManager, PreferenceChangeSubscriber {

    private val configState: MutableStateFlow<NetworkSettings> = MutableStateFlow(value = loadConfig())
    private val policyKeys = FixedSettingsPolicy.storageValues(isDebugBuild = false).keys

    private val port = PreferencePort(
        PreferenceScope.NETWORK, writes, scope, ioDispatcher,
        configState, ::loadConfig, ::encode, policyKeys, ::normalize,
    )

    init { preferenceChangeBroker.subscribe(this) }

    override fun getConfig(): NetworkSettings = configState.value
    override fun getConfigFlow(): Flow<NetworkSettings> = configState

    override fun save(config: NetworkSettings) = port.save(config)
    override fun saveChanges(previous: NetworkSettings, next: NetworkSettings) = port.saveChanges(previous, next)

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

    override fun receive(scope: PreferenceScope) = port.receive(scope)
}

enum class NetworkSettingKey(val value: String) {
    BackgroundOperations("backgroundOperations"),
    RemoteImageCacheSizeMiB("remoteImageCacheSizeMiB"),
}

interface NetworkSettingsPreferenceManager : PreferenceManager<NetworkSettings>

/** Zero disables the target or warning. All other choices are binary mebibytes. */
enum class StorageLimitKey {
    APP_CODE, MAIL_DATABASES, ATTACHMENTS, OFFLINE_MESSAGES,
    OTHER_CACHE, OTHER_DATA, EXPIRED_PREVIEWS, RENDERED_MESSAGES;

    val key: String get() = LiveSettings.limits[ordinal].key
    val defaultMiB: Int get() = LiveSettings.limits[ordinal].defaultMiB
    val isMailCacheTarget: Boolean get() = LiveSettings.limits[ordinal].mailTarget

    companion object {
        private val byKey = entries.associateBy { it.key }
        fun fromKey(key: String): StorageLimitKey? = byKey[key]
    }
}

class StorageLimits private constructor(private val values: Map<StorageLimitKey, Int>) {
    constructor() : this(emptyMap())

    fun value(key: StorageLimitKey): Int = values[key] ?: key.defaultMiB

    fun withValue(key: StorageLimitKey, mib: Int): StorageLimits {
        require(mib in CHOICES_MIB)
        return StorageLimits(if (mib == key.defaultMiB) values - key else values + (key to mib))
    }

    override fun equals(other: Any?): Boolean = other is StorageLimits && values == other.values
    override fun hashCode(): Int = values.hashCode()

    companion object {
        val CHOICES_MIB = LiveSettings.sizes
        const val BYTES_PER_MIB = 1024L * 1024L
    }
}
