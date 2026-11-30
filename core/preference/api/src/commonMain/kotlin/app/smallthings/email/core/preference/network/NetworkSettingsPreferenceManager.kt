package app.smallthings.email.core.preference.network

import app.smallthings.email.core.preference.PreferenceManager

enum class NetworkSettingKey(val value: String) {
    BackgroundOperations("backgroundOperations"),
    RemoteImageCacheSizeMiB("remoteImageCacheSizeMiB"),
}

interface NetworkSettingsPreferenceManager : PreferenceManager<NetworkSettings>
