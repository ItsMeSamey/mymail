package app.smallthings.email.core.preference

import app.smallthings.email.core.preference.debugging.DebugSettingKey
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingKey
import app.smallthings.email.core.preference.display.inboxSettings.DisplayInboxSettingKey
import app.smallthings.email.core.preference.display.miscSettings.DisplayMiscSettingKey
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettingKey
import app.smallthings.email.core.preference.display.visualSettings.message.list.DisplayMessageListSettingKey
import app.smallthings.email.core.preference.interaction.InteractionSettingKey
import app.smallthings.email.core.preference.network.NetworkSettingKey
import app.smallthings.email.core.preference.network.StorageLimitKey
import app.smallthings.email.core.preference.notification.NotificationSettingKey
import app.smallthings.email.core.preference.privacy.PrivacySettingKey

object PreferenceScopeRegistry {

    private val map: Map<String, PreferenceScope> = buildMap {

        DebugSettingKey.entries.forEach { put(it.value, PreferenceScope.DEBUGGING) }
        InteractionSettingKey.entries.forEach { put(it.value, PreferenceScope.INTERACTION) }
        put(StorageLimitKey.RENDERED_MESSAGES.key, PreferenceScope.NETWORK)
        put(StorageLimitKey.EXPIRED_PREVIEWS.key, PreferenceScope.NETWORK)
        NetworkSettingKey.entries.forEach { put(it.value, PreferenceScope.NETWORK) }
        NotificationSettingKey.entries.forEach { put(it.value, PreferenceScope.NOTIFICATION) }
        PrivacySettingKey.entries.forEach { put(it.value, PreferenceScope.PRIVACY) }

        DisplayCoreSettingKey.entries.forEach {
            put(it.value, PreferenceScope.DISPLAY_CORE)
        }

        DisplayInboxSettingKey.entries.forEach {
            put(it.value, PreferenceScope.DISPLAY_INBOX)
        }

        DisplayMiscSettingKey.entries.forEach {
            put(it.value, PreferenceScope.DISPLAY_MISC)
        }

        DisplayVisualSettingKey.entries.forEach {
            put(it.value, PreferenceScope.DISPLAY_VISUAL)
        }

        DisplayMessageListSettingKey.entries.forEach {
            put(it.value, PreferenceScope.DISPLAY_VISUAL_MESSAGE_LIST)
        }
    }

    fun getScope(key: String): PreferenceScope =
        map[key] ?: PreferenceScope.ALL
}

fun getPreferenceScope(changedKey: String): PreferenceScope {
    return PreferenceScopeRegistry.getScope(changedKey)
}
