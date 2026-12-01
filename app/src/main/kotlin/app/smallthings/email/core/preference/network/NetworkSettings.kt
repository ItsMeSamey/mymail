package app.smallthings.email.core.preference.network

import app.smallthings.email.core.preference.BackgroundOps

val NETWORK_SETTINGS_DEFAULT_BACKGROUND_OPS = BackgroundOps.ALWAYS

const val NETWORK_SETTINGS_DEFAULT_REMOTE_IMAGE_CACHE_SIZE_MIB = 64
val NETWORK_SETTINGS_REMOTE_IMAGE_CACHE_SIZES_MIB = setOf(16, 32, 64, 128, 256)

data class NetworkSettings(
    val backgroundOps: BackgroundOps = NETWORK_SETTINGS_DEFAULT_BACKGROUND_OPS,
    val remoteImageCacheSizeMiB: Int = NETWORK_SETTINGS_DEFAULT_REMOTE_IMAGE_CACHE_SIZE_MIB,
    val storageLimits: StorageLimits = StorageLimits(),
)
