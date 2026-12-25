package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.XmlResourceParser
import androidx.annotation.XmlRes
import app.smallthings.email.android.R
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.backend.StorageBackend
import app.smallthings.email.core.preference.LiveSettings
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import org.xmlpull.v1.XmlPullParser

/** Never follow links. Only multiply linked files need identities retained during this scan. */
internal suspend fun measureLocalFiles(roots: List<File>, vararg excluded: File): Long {
    val excludedPaths = excluded.map { it.toPath() }.toSet()
    val active = coroutineContext
    val links = mutableSetOf<Any>()
    val total = StorageBackend.ByteCounter()
    val visitor = object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            active.ensureActive()
            return if (dir in excludedPaths) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
        }
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            active.ensureActive()
            if (attrs.isRegularFile && file !in excludedPaths) {
                if (storageLinkCount(file) == 1L || links.add(attrs.fileKey() ?: throw IOException("File identity unavailable"))) {
                    total.add(attrs.size())
                }
            }
            return FileVisitResult.CONTINUE
        }
    }
    for (root in roots.distinct()) {
        active.ensureActive()
        try {
            if (Files.isSymbolicLink(root.toPath())) throw IOException("Storage root unavailable")
            Files.walkFileTree(root.toPath(), visitor)
        } catch (_: NoSuchFileException) {
            if (!Files.notExists(root.toPath(), NOFOLLOW_LINKS)) throw IOException("Storage changed during measurement")
        }
    }
    return total.finish()
}

internal fun storageLinkCount(path: Path): Long = try {
    (Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS) as Number).toLong()
} catch (_: UnsupportedOperationException) {
    android.system.Os.lstat(path.toString()).st_nlink.toLong()
} catch (_: IllegalArgumentException) {
    android.system.Os.lstat(path.toString()).st_nlink.toLong()
}

internal data class SettingsSearchEntry(
    val key: String,
    val screen: String?,
    val title: String,
    val summary: String?,
    val breadcrumbs: String,
    val entries: String?,
)

internal object SettingsSearchNative {
    init { MailNativeLibrary.load() }

    @JvmStatic external fun navigationV1(phase: Int, input: Int, facts: Int): Int
    @JvmStatic external fun controlsV1(): String
    @JvmStatic external fun accountV1(section: Int): String
    @JvmStatic external fun rankV1(catalog: String, rowEnds: IntArray, needle: String, queryLength: Int): IntArray
    @JvmStatic external fun historyV1(stored: Array<String?>, query: String?): Array<String>?
}

/** Reads metadata only: constructing this index never instantiates or writes a Preference. */
internal class SettingsSearchIndex(
    private val context: Context,
    private val debugBuild: Boolean,
    private val fontsDisabled: Boolean,
) {
    private val locale = context.resources.configuration.locales[0]
    val entries: List<SettingsSearchEntry> = read()

    // One immutable UTF-16 catalog from the same resource/locale snapshot as entries.
    // Lowercase whole strings exactly as before: context around each character matters.
    private val rowEnds = IntArray(entries.size)
    private val catalog = buildString {
        entries.forEachIndexed { index, entry ->
            val row = listOfNotNull(entry.title, entry.summary, entry.entries, entry.breadcrumbs)
                .filter { it.isNotEmpty() }.joinToString(separator = "ø", prefix = "ø")
            append(row.lowercase(locale))
            rowEnds[index] = length
        }
    }

    fun search(query: String): List<SettingsSearchEntry> {
        if (query.isEmpty()) return emptyList()
        val hits = SettingsSearchNative.rankV1(catalog, rowEnds, ("ø" + query).lowercase(locale), query.length)
        return hits.map { entries[it] }
    }

    fun find(key: String, screen: String?): SettingsSearchEntry? {
        val target = canonicalGeneralSettingsRoot(screen, key)
        return entries.firstOrNull { it.key == key && it.screen == target }
    }

    private data class Parent(val depth: Int, val title: String?, val screen: String?, val excluded: Boolean)

    private fun read(): List<SettingsSearchEntry> = buildList {
        readScreen(R.xml.general_settings, emptyList(), this)
        add(SettingsSearchEntry(
            key = CONNECTED_APPS, screen = null, title = context.getString(R.string.mcp_connected_apps),
            summary = null, breadcrumbs = "",
            entries = listOf(R.string.mcp_agent_access, R.string.mcp_connections).joinToString("ø") { context.getString(it) },
        ))
    }

    private fun readScreen(@XmlRes xml: Int, ancestors: List<Parent>, results: MutableList<SettingsSearchEntry>) {
        val parents = ancestors.toMutableList()
        val startDepth = ancestors.lastOrNull()?.depth ?: 0
        context.resources.getXml(xml).use { parser ->
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                val depth = startDepth + parser.depth
                if (event == XmlPullParser.START_TAG) {
                    val type = parser.name.substringAfterLast('.')
                    val screen = type == "PreferenceScreen"
                    val category = type.endsWith("PreferenceCategory")
                    val key = parser.text(ANDROID, "key")
                    val title = parser.text(ANDROID, "title")
                    val excluded = parents.any { it.excluded } ||
                        (!debugBuild && key in GeneralSettingsActivity.DEBUG_PREFERENCE_KEYS) ||
                        (fontsDisabled && key == GeneralSettingsSection.Fonts.key)
                    val section = if (screen && parser.depth > 1) GeneralSettingsSection.fromKey(key) else null
                    if (section != null) {
                        if (!excluded) readScreen(section.preferences, parents, results)
                    } else {
                        if (!excluded && !category && !key.isNullOrEmpty() && !title.isNullOrEmpty() &&
                            !parser.getAttributeBooleanValue(APP, "settingsSearchIgnore", false)
                        ) {
                            val summary = if (parser.getAttributeValue(APP, "settingsSearchSummary") != null) {
                                parser.text(APP, "settingsSearchSummary")
                            } else {
                                parser.text(ANDROID, "summary")
                            }
                            val values = parser.getAttributeResourceValue(ANDROID, "entries", 0)
                            results.add(
                                SettingsSearchEntry(
                                    key = key,
                                    screen = parents.lastOrNull { it.screen != null }?.screen,
                                    title = title,
                                    summary = summary?.takeIf { it.isNotEmpty() },
                                    breadcrumbs = parents.mapNotNull { it.title?.takeIf(String::isNotEmpty) }
                                        .joinToString(" > "),
                                    entries = if (values != 0) {
                                        context.resources.getStringArray(values).joinToString(",")
                                    } else {
                                        null
                                    },
                                ),
                            )
                        }
                        if (screen || category) parents += Parent(depth, title, key.takeIf { screen }, excluded)
                    }
                } else if (event == XmlPullParser.END_TAG && parents.lastOrNull()?.depth == depth) {
                    parents.removeAt(parents.lastIndex)
                }
                event = parser.next()
            }
        }
    }

    private fun XmlResourceParser.text(namespace: String, name: String): String? {
        val resource = getAttributeResourceValue(namespace, name, 0)
        return if (resource != 0) context.getString(resource) else getAttributeValue(namespace, name)
    }

    companion object {
        val CONNECTED_APPS get() = LiveSettings.connectedApps
        private const val ANDROID = "http://schemas.android.com/apk/res/android"
        private const val APP = "http://schemas.android.com/apk/res-auto"
    }
}
