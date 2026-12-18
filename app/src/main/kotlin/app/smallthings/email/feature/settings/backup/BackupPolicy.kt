package app.smallthings.email.legacy.preferences

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.feature.account.storage.serializer.ServerSettingsDtoSerializer
import app.smallthings.email.legacy.notification.NotificationLightDecoder
import app.smallthings.email.legacy.preferences.legacy.FolderClass
import java.util.Collections

/** Materialize trusted tables separately so opening preferences need not
 * resolve account dependencies or touch file and server storage. */
internal object BackupPolicy {
    fun table(id: Int): Map<String, String> {
        MailNativeLibrary.load()
        val data = checkNotNull(Settings.policyV1(id))
        return buildMap {
            for (line in data.lineSequence()) {
                if (line.isEmpty()) continue
                val tab = line.indexOf('\t')
                check(tab > 0 && put(line.substring(0, tab), line.substring(tab + 1)) == null)
            }
        }
    }

    fun project(op: Int, flags: Int, rows: IntArray): IntArray {
        MailNativeLibrary.load()
        return checkNotNull(Settings.projectV1(op, flags, rows))
    }

    val release by lazy { table(0) }
    val debug by lazy { table(1) }
    val account by lazy { table(2) }
    val shortcuts by lazy { table(3).mapValues { it.value.toBooleanStrict() } }
    val aliases by lazy { table(4) }
    val roles by lazy { table(5) }
    private val withFont by lazy { table(6) }
    private val optional by lazy { table(7) }
    val globals by lazy { table(10) }
    val accounts by lazy { table(11) }
    val folders by lazy { table(12) }
    private val combined by lazy { table(20) }
    private val ignored by lazy { table(21) }

    fun preserve(version: Int, source: InternalSettingsMap, output: MutableMap<String, Any?>) {
        for ((key, target) in if (version < 31) withFont else optional) {
            if (key !in source) output.remove(target)
        }
    }

    @JvmStatic
    fun hooks(scope: Int): Map<Int, SettingsUpgrader> =
        Collections.unmodifiableMap(table(30 + scope).entries.associate { (version, service) ->
            version.toInt() to BackupEdits.bind(
                version.toInt(),
                if (service == "light") DI.get(NotificationLightDecoder::class.java) else null,
                if (service == "server") ServerSettingsDtoSerializer() else null,
            )
        })

    fun combinedHooks(): Map<Int, CombinedSettingsUpgraderFactory> =
        combined.keys.associate { key -> key.toInt() to { combinedHook(key.toInt()) } }

    fun combinedHook(version: Int): CombinedSettingsUpgrader {
        val spec = combined.getValue(version.toString())
        return CombinedSettingsUpgrader { account ->
            if (version == 104) avatar(account, spec)
            else folderSettings(account, version, spec.substringBefore(':'), spec.substringAfter(':'))
        }
    }

    private fun avatar(account: ValidatedSettings.Account, key: String): ValidatedSettings.Account {
        val current = account.settings[key] as? String
        val name = account.name
        val email = account.identities.firstOrNull()?.email
        val flags = flag(current != null && current != "XX", 1) or
            flag(!name.isNullOrEmpty(), 2) or flag(!email.isNullOrEmpty(), 4)
        val source = when (project(104, flags, intArrayOf()).single()) {
            0 -> return account
            1 -> name!!
            2 -> email!!
            3 -> "XX"
            else -> error("Unknown monogram source")
        }
        // Kotlin takes UTF-16 code units before invariant uppercase.
        val monogram = source.replace(" ", "").take(2).uppercase()
        if (monogram == current) return account
        return account.copy(settings = account.settings.toMutableMap().apply { this[key] = monogram })
    }

    private fun folderSettings(
        account: ValidatedSettings.Account,
        version: Int,
        source: String,
        target: String,
    ): ValidatedSettings.Account {
        val mode = account.settings[source] as? FolderMode ?: FolderMode.NONE
        val excluded: Set<String> = if (version == 96) buildSet {
            for ((key, inbox) in ignored) {
                val name = account.settings[key] as? String ?: continue
                if (!name.equals(inbox, ignoreCase = true)) add(name)
            }
        } else emptySet()
        val rows = IntArray(account.folders.size) { index ->
            val folder = account.folders[index]
            fun code(key: String) = (folder.settings[key] as? FolderClass ?: FolderClass.NO_CLASS).ordinal
            code("notifyMode") or (code("pushMode") shl 2) or (code("syncMode") shl 4) or
                (code("displayMode") shl 6) or flag(folder.name in excluded, 256)
        }
        val enabled = project(version, mode.ordinal, rows)
        check(enabled.size == rows.size)
        return account.copy(folders = account.folders.mapIndexed { index, folder ->
            folder.copy(settings = folder.settings.toMutableMap().apply { this[target] = enabled[index] != 0 })
        })
    }

    fun flag(on: Boolean, bit: Int) = if (on) bit else 0
}
