package app.smallthings.email.core.preference

import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.preference.debugging.DebugSettingKey
import app.smallthings.email.core.preference.debugging.DebuggingSettings
import app.smallthings.email.core.preference.display.DisplaySettings
import app.smallthings.email.core.preference.display.coreSettings.withDisplayCoreWrite
import app.smallthings.email.core.preference.interaction.InteractionSettings
import app.smallthings.email.core.preference.network.NetworkSettingKey
import app.smallthings.email.core.preference.network.NetworkSettings
import app.smallthings.email.core.preference.notification.NotificationPreference
import app.smallthings.email.core.preference.notification.NotificationSettingKey
import app.smallthings.email.core.preference.privacy.PrivacySettings
import app.smallthings.email.core.preference.storage.InMemoryStorage
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.legacy.preferences.BackupPolicy
import app.smallthings.email.legacy.ui.settings.general.SettingsSearchNative
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import net.thunderbird.components.core.logging.Logger

/**
 * Interface for managing preferences of a specific type.
 *
 * This interface provides methods to save, retrieve, and observe changes to a configuration object.
 *
 * @param T The type of the configuration object being managed.
 */
interface PreferenceManager<T> {
    /**
     * Saves the given configuration.
     *
     * @param config The configuration of type [T] to be saved.
     */
    fun save(config: T)

    /** Applies the changes made relative to the original configuration snapshot. */
    fun saveChanges(previous: T, next: T) = save(next)

    /**
     * Retrieves a snapshot of the current configuration.
     *
     * **Note:** This function provides a one-time snapshot of the configuration.
     * For observing configuration changes reactively, it is recommended to use [getConfigFlow] instead.
     *
     * @return The current configuration of type [T].
     */
    fun getConfig(): T

    /**
     * Returns a [Flow] that emits the configuration whenever it changes.
     *
     * This allows observing changes to the configuration in a reactive way.
     *
     * @return A [Flow] of [T] representing the configuration.
     */
    fun getConfigFlow(): Flow<T>
}

/**
 * Updates the configuration by applying the given [updater] function to the current configuration.
 *
 * This function is an inline extension function for [PreferenceManager].
 * It retrieves the current configuration, applies the [updater] function to it,
 * and then saves the updated configuration.
 *
 * @param T The type of the configuration.
 * @param updater A lambda function that takes the current configuration of type [T]
 *  and returns the updated configuration of type [T].
 */
inline fun <reified T> PreferenceManager<T>.update(updater: (T) -> T) {
    val config = getConfig()
    saveChanges(config, updater(config))
}

class DefaultPreferenceChangeBroker(
    private val subscribers: MutableSet<PreferenceChangeSubscriber> = mutableSetOf(),
) : PreferenceChangeBroker, PreferenceChangePublisher {

    private val lock = Any()

    override fun subscribe(subscriber: PreferenceChangeSubscriber) {
        synchronized(lock) {
            subscribers.add(subscriber)
        }
    }

    override fun unsubscribe(subscriber: PreferenceChangeSubscriber) {
        synchronized(lock) {
            subscribers.remove(subscriber)
        }
    }

    override fun publish(scope: PreferenceScope) {
        val currentSubscribers = synchronized(lock) { HashSet(subscribers) }

        for (subscriber in currentSubscribers) {
            subscriber.receive(scope)
        }
    }
}

/**
 * Product choices enforced below the UI, including imported and previously stored preferences.
 * Legacy wire keys remain readable and are written with the supported values.
 */
object FixedSettingsPolicy {
    // Backup v30 records individual direct toolbar shortcuts. Refile owns its supported actions in a submenu.
    internal val readerShortcutValues: Map<String, Boolean> get() = BackupPolicy.shortcuts

    // Same authoritative policy as storage and import, not a second set of
    // product defaults. The editor here is the journal's string recorder.
    internal fun record(editor: StorageEditor, key: String) {
        editor.putString(key, BackupPolicy.release.getValue(key))
    }

    private fun flag(key: NotificationSettingKey) = BackupPolicy.release.getValue(key.value).toBooleanStrict()

    fun normalize(settings: NetworkSettings): NetworkSettings = settings.copy(
        backgroundOps = BackgroundOps.valueOf(BackupPolicy.release.getValue(NetworkSettingKey.BackgroundOperations.value)),
    )

    fun normalize(settings: NotificationPreference): NotificationPreference = settings.copy(
        isQuietTimeEnabled = flag(NotificationSettingKey.QuietTimeEnabled),
        isNotificationDuringQuietTimeEnabled = flag(NotificationSettingKey.NotificationDuringQuietTimeEnabled),
        isSummaryDeleteActionEnabled = flag(NotificationSettingKey.IsSummaryDeleteActionEnabled),
        isShowContactPictureInNotification = flag(NotificationSettingKey.ShowContactPictureInNotification),
        lockScreenNotificationVisibility = LockScreenNotificationVisibility.valueOf(
            BackupPolicy.release.getValue(NotificationSettingKey.LockScreenNotificationVisibility.value),
        ),
    )

    fun normalize(settings: DebuggingSettings, isDebugBuild: Boolean): DebuggingSettings {
        val forced = storageValues(isDebugBuild)
        return settings.copy(
            isDebugLoggingEnabled = forced[DebugSettingKey.EnableDebugLogging.value]?.toBooleanStrict()
                ?: settings.isDebugLoggingEnabled,
            isSyncLoggingEnabled = forced[DebugSettingKey.EnableSyncDebugLogging.value]?.toBooleanStrict()
                ?: settings.isSyncLoggingEnabled,
            isSensitiveLoggingEnabled = forced.getValue(DebugSettingKey.EnableSensitiveLogging.value).toBooleanStrict(),
        )
    }

    /** String representation used by the existing storage and settings backup converters. */
    fun storageValues(isDebugBuild: Boolean): Map<String, String> =
        if (isDebugBuild) BackupPolicy.debug else BackupPolicy.release
}

/**
 * Stores a snapshot of the app's general settings.
 *
 * When adding a setting here, make sure to also add it in these places:
 * - [GeneralSettingsManager] (write function)
 * - [GeneralSettingsDescriptions]
 */
// TODO: Move over settings from LegacyMail
data class GeneralSettings(
    val platformConfigProvider: PlatformConfigProvider,
    val network: NetworkSettings = NetworkSettings(),
    val notification: NotificationPreference = NotificationPreference(),
    val display: DisplaySettings = DisplaySettings(),
    val privacy: PrivacySettings = PrivacySettings(),
    val debugging: DebuggingSettings = DebuggingSettings(isDebugLoggingEnabled = platformConfigProvider.isDebug),
    val interaction: InteractionSettings = InteractionSettings(),
)

enum class BackgroundSync {
    ALWAYS,
    NEVER,
    FOLLOW_SYSTEM_AUTO_SYNC,
}

enum class BodyContentType {
    TEXT_HTML,
    TEXT_PLAIN,
}

enum class AppTheme {
    LIGHT,
    DARK,
    FOLLOW_SYSTEM,
}

enum class SubTheme {
    LIGHT,
    DARK,
    USE_GLOBAL,
}

enum class BackgroundOps {
    ALWAYS,
    NEVER,
    WHEN_CHECKED_AUTO_SYNC,
}

/**
 * Historic backup values. Layout is chosen from the current window, not from this enum.
 */
enum class SplitViewMode {
    ALWAYS,
    NEVER,
    WHEN_IN_LANDSCAPE,
    WHEN_UNFOLDED,
}

/**
 * Controls behaviour of delete button in notifications.
 */
enum class NotificationQuickDelete {
    ALWAYS,
    FOR_SINGLE_MSG,
    NEVER,
}

enum class LockScreenNotificationVisibility {
    EVERYTHING,
    SENDERS,
    MESSAGE_COUNT,
    APP_NAME,
    NOTHING,
}

enum class AnimationPreference {
    ON,
    OFF,
    FOLLOW_SYSTEM,
}

/**
 * Retrieve and modify general settings.
 *
 */
interface GeneralSettingsManager : PreferenceManager<GeneralSettings> {
    /** Admits a short settings transformation against the latest effective configuration. */
    fun update(updater: (GeneralSettings) -> GeneralSettings) {
        save(updater(getConfig()))
    }

    @Deprecated(
        message = "Use PreferenceManager<GeneralSettings>.getConfig() instead",
        replaceWith = ReplaceWith(
            expression = "getConfig()",
        ),
    )
    fun getSettings(): GeneralSettings

    @Deprecated(
        message = "Use PreferenceManager<GeneralSettings>.getConfigFlow() instead",
        replaceWith = ReplaceWith(
            expression = "getConfigFlow()",
        ),
    )
    fun getSettingsFlow(): Flow<GeneralSettings>
}

internal enum class Control {
    Correspondents, SenderFirst, ContactName, ContactPicture, Threaded, AutoFit, Incognito, Debug, SyncDebug,
    Theme, RemoteImages, PreviewLines, DateFormat, Confirmations, SwipeRight, SwipeLeft, AfterRemoval, AfterUnread,
}

/** Static descriptors only. Android owns storage, typed copies and native font scaling. */
internal object LiveSettings {
    class Font(val key: String, val storage: String, val default: Int, val affectsRow: Boolean, val zoom: Boolean)
    class Limit(val key: String, val defaultMiB: Int, val mailTarget: Boolean)

    private val controls: Map<String, Control>
    private val fontIndices: Map<String, Int>
    private val chipFirst: Int
    private val chipDefault: Int
    private val chipSizes: IntArray
    val zoomKey: String
    private val toggles: BooleanArray
    val themes: List<String>
    val confirmation: List<String>
    val fonts: List<Font>
    val limits: List<Limit>
    val sizes: List<Int>
    val images: Set<Int>
    val sections: List<String>
    val debugKeys: List<String>
    val connectedApps: String
    private val aliases: Map<String, String>
    private val moves: List<List<String>>

    init {
        val data = SettingsSearchNative.controlsV1().lineSequence().filter { it.isNotEmpty() }
            .map { it.split('\t') }.groupBy { it.first() }
        fun tokens(group: String, count: Int) = data.getValue(group).map { it[1] }.also { check(it.size == count) }
        controls = tokens("field", Control.entries.size).withIndex().associate { it.value to Control.entries[it.index] }
        check(controls.size == Control.entries.size)
        toggles = BooleanArray(controls.size) { data.getValue("field")[it][2].toBooleanStrict() }
        themes = tokens("theme", AppTheme.entries.size)
        confirmation = tokens("confirm", 6)
        fonts = data.getValue("font").map { Font(it[1], it[2], it[3].toInt(), it[4].toBooleanStrict(), it[5].toBooleanStrict()) }
        limits = data.getValue("limit").map { Limit(it[1], it[2].toInt(), it[3].toBooleanStrict()) }
        check(fonts.size == 11 && limits.size == 8)
        zoomKey = fonts.single { it.zoom }.key
        fontIndices = fonts.withIndex().filterNot { it.value.zoom }.associate { it.value.key to it.index }
        val chips = data.getValue("compose-chip").single()
        chipFirst = chips[1].toInt()
        chipDefault = chips[2].toInt()
        chipSizes = IntArray(chips.size - 3) { chips[it + 3].toInt() }
        sizes = data.getValue("size").map { it[1].toInt() }.toTypedArray().asList()
        sections = java.util.Collections.unmodifiableList(tokens("section", 5))
        debugKeys = java.util.Collections.unmodifiableList(tokens("debug", 5))
        connectedApps = tokens("connected", 1).single()
        aliases = data.getValue("alias").associate { it[1] to it[2] }
        moves = data.getValue("moved")
        images = data.getValue("image").mapTo(linkedSetOf()) { it[1].toInt() }
    }

    fun resolve(root: String, target: String?): String {
        if (target != null) moves.firstOrNull { it[1] == root && it[2] == target }?.let { return it[3] }
        return aliases[root] ?: root
    }

    operator fun get(key: String) = controls[key]
    fun toggle(key: String) = controls[key]?.takeIf { toggles[it.ordinal] }
    fun font(key: String) = fontIndices[key]
    fun composerChipSp(input: Int): Int = chipSizes.getOrElse(input - chipFirst) { chipDefault }
}

/** Orders asynchronous typed edits and general settings imports for one storage provider. */
class PendingPreferenceWrites(
    private val storageProvider: StorageProvider,
    private val logger: Logger,
) {
    private data class Edit(val revision: Long, val value: String?)

    private val lock = Any()
    private var committed = storageProvider.storage
    private var storageGeneration = 0L
    private var revision = 0L
    private var importingKeys: Set<String> = emptySet()
    private val pending = mutableMapOf<String, Edit>()

    internal fun snapshot(): Storage {
        val (stored, edits) = synchronized(lock) { committed to pending.toMap() }
        if (edits.isEmpty()) return stored
        return PreferenceStorageOverlay(stored, edits.mapValues { (_, edit) -> edit.value }, logger)
    }

    internal fun <T> admit(
        previous: T,
        next: T,
        encode: (StorageEditor, T) -> Unit,
        policyKeys: Set<String>,
    ) {
        val oldValues = record(previous, encode)
        val newValues = record(next, encode)
        synchronized(lock) {
            val changed = newValues.filter { (key, value) ->
                oldValues[key] != value ||
                    (key in policyKeys && effectiveValue(key) != value)
            }
            if (changed.isEmpty()) return
            val admitted = ++revision
            changed.forEach { (key, value) -> pending[key] = Edit(admitted, value) }
        }
    }

    /** A native stale-choice check. Unconditional writes continue to use normal revision ordering. */
    internal fun <T> admitChoiceIfCurrent(
        key: String,
        expectedRaw: String?,
        next: T,
        encode: (StorageEditor, T) -> Unit,
    ) {
        val value = checkNotNull(record(next, encode)[key])
        synchronized(lock) {
            if (key in importingKeys || effectiveValue(key) != expectedRaw) return
            pending[key] = Edit(++revision, value)
        }
    }

    private fun effectiveValue(key: String): String? {
        val edit = pending[key]
        return if (edit == null) committed.getStringOrNull(key) else edit.value
    }

    fun scheduleFlush(scope: CoroutineScope, dispatcher: CoroutineDispatcher) {
        if (synchronized(lock) { pending.isEmpty() }) return
        // An immediate dispatcher could otherwise enter the provider monitor on the admitting thread.
        val background = if (dispatcher.isDispatchNeeded(scope.coroutineContext)) dispatcher else Dispatchers.IO
        scope.launch(background) { flush() }
    }

    internal fun flush(): Boolean {
        val saved = try {
            storageProvider.withDisplayCoreWrite(::commitPending)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!saved) logger.warn("PendingPreferenceWrites") { "Could not save typed preferences" }
        return saved
    }

    private fun commitPending(): Boolean {
        val batch = synchronized(lock) { pending.toMap() }
        if (batch.isEmpty()) return true

        val editor = storageProvider.createStorageEditor()
        batch.forEach { (key, edit) -> editor.putString(key, edit.value) }
        if (!editor.commit()) return false

        refreshCommitted {
            batch.forEach { (key, edit) ->
                if (pending[key] == edit) pending.remove(key)
            }
        }
        return true
    }

    fun commitImport(keys: Set<String>, commit: () -> Boolean, onCommitted: () -> Unit): Boolean =
        storageProvider.withDisplayCoreWrite {
            val watermark = synchronized(lock) {
                importingKeys = keys.toSet()
                revision
            }
            try {
                if (!commit()) return@withDisplayCoreWrite false
                refreshCommitted {
                    keys.forEach { key ->
                        if (pending[key]?.revision?.let { it <= watermark } == true) pending.remove(key)
                    }
                }
            } finally {
                synchronized(lock) { importingKeys = emptySet() }
            }
            onCommitted()
            true
        }

    // Broker callers can announce compatible editors outside this journal. Read the provider's
    // initialized RAM snapshot without holding the journal lock and never replace a newer snapshot.
    internal fun refreshCommitted() = refreshCommitted {}

    private fun refreshCommitted(onRefreshed: () -> Unit) {
        while (true) {
            val generation = synchronized(lock) { storageGeneration }
            val stored = storageProvider.storage
            synchronized(lock) {
                if (generation == storageGeneration) {
                    if (committed !== stored) {
                        committed = stored
                        storageGeneration++
                    }
                    onRefreshed()
                    return
                }
            }
        }
    }

    private fun <T> record(config: T, encode: (StorageEditor, T) -> Unit): Map<String, String?> =
        RecordingPreferenceEditor().apply { encode(this, config) }.values
}

private class RecordingPreferenceEditor : StorageEditor {
    val values = mutableMapOf<String, String?>()

    override fun putBoolean(key: String, value: Boolean): StorageEditor = putString(key, value.toString())
    override fun putInt(key: String, value: Int): StorageEditor = putString(key, value.toString())
    override fun putLong(key: String, value: Long): StorageEditor = putString(key, value.toString())
    override fun putString(key: String, value: String?): StorageEditor = apply { values[key] = value }
    override fun remove(key: String): StorageEditor = putString(key, null)
    override fun commit(): Boolean = error("Preference encoders only stage values")
}

private class PreferenceStorageOverlay(
    private val committed: Storage,
    private val edits: Map<String, String?>,
    logger: Logger,
) : Storage {
    private val pending = InMemoryStorage(edits.mapNotNull { (key, value) -> value?.let { key to it } }.toMap(), logger)

    private fun source(key: String): Storage = if (key in edits) pending else committed

    override fun isEmpty(): Boolean = getAll().isEmpty()
    override fun contains(key: String): Boolean = source(key).contains(key)
    override fun getAll(): Map<String, String> = (committed.getAll() - edits.keys) + pending.getAll()
    override fun getBoolean(key: String, defValue: Boolean): Boolean = source(key).getBoolean(key, defValue)
    override fun getInt(key: String, defValue: Int): Int = source(key).getInt(key, defValue)
    override fun getLong(key: String, defValue: Long): Long = source(key).getLong(key, defValue)
    override fun getString(key: String): String = source(key).getString(key)
    override fun getStringOrDefault(key: String, defValue: String): String = source(key).getStringOrDefault(key, defValue)
    override fun getStringOrNull(key: String): String? = source(key).getStringOrNull(key)
}

/**
 * Subscribe to be notified about changes in the preferences.
 */
fun interface PreferenceChangeSubscriber {

    /**
     * Called when preferences within a given scope have changed.
     * @param scope The [PreferenceScope] indicating which category of preferences
     * has been updated.
     */
    fun receive(scope: PreferenceScope)
}
