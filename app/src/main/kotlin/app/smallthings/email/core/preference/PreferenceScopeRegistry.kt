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
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow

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

/**
 * Broker to manage subscribers and notify them about changes in the preferences, when the
 * [PreferenceChangePublisher] publishes a change.
 */
interface PreferenceChangeBroker {

    /**
     * Subscribe to preference changes.
     *
     * @param subscriber The subscriber to be notified about preference changes.
     */
    fun subscribe(subscriber: PreferenceChangeSubscriber)

    /**
     * Unsubscribe from preference changes.
     *
     * @param subscriber The subscriber that no longer wants to be notified about preference changes.
     */
    fun unsubscribe(subscriber: PreferenceChangeSubscriber)
}

/**
 * Publishes changes of preferences to all subscribers.
 * The change can be scoped to a specific category of preferences or applied globally.
 * @see PreferenceScope for available scopes of preference changes.
 */
interface PreferenceChangePublisher {

    /**
     * Publish a change in the preferences.
     * @param scope Defines which category of preferences has changed.
     * By default, [PreferenceScope.ALL] is used, indicating a global change affecting all preferences.
     */
    fun publish(scope: PreferenceScope = PreferenceScope.ALL)
}

/** One admission monitor per typed Android owner. The storage journal
 * remains authoritative; never take its provider monitor under this one. */
internal class PreferencePort<T>(
    private val target: PreferenceScope,
    private val writes: PendingPreferenceWrites,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val state: MutableStateFlow<T>,
    private val read: (Storage) -> T,
    private val encode: (StorageEditor, T) -> Unit,
    private val policyKeys: Set<String> = emptySet(),
    private val normalize: (T) -> T = { it },
    private val onReload: (T) -> Unit = {},
) {
    fun save(next: T) = synchronized(this) { admit(read(writes.snapshot()), next) }
    fun saveChanges(previous: T, next: T) = synchronized(this) { admit(previous, next) }

    private fun admit(previous: T, next: T) {
        writes.admit(normalize(previous), normalize(next), encode, policyKeys)
        reload()
        writes.scheduleFlush(scope, dispatcher)
    }

    private fun reload() {
        state.value = read(writes.snapshot()).also(onReload)
    }

    fun receive(source: PreferenceScope) {
        if (source != PreferenceScope.ALL && source != target) return
        writes.refreshCommitted()
        synchronized(this) { reload() }
    }
}

enum class PreferenceScope {
    ALL,
    DEBUGGING,
    DISPLAY_CORE,
    DISPLAY_INBOX,
    DISPLAY_MISC,
    DISPLAY_VISUAL,
    DISPLAY_VISUAL_MESSAGE_LIST,
    INTERACTION,
    NETWORK,
    NOTIFICATION,
    PRIVACY,
}
