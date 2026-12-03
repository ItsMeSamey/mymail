package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.XmlResourceParser
import androidx.annotation.XmlRes
import app.smallthings.email.android.R
import java.util.Locale
import org.xmlpull.v1.XmlPullParser

internal data class SettingsSearchEntry(
    val key: String,
    val screen: String?,
    val title: String,
    val summary: String?,
    val breadcrumbs: String,
    val entries: String?,
) {
    internal fun score(query: String, locale: Locale): Float {
        if (query.isEmpty()) return 0f
        val information = listOfNotNull(title, summary, entries, breadcrumbs)
            .filter { it.isNotEmpty() }.joinToString(separator = "ø", prefix = "ø").lowercase(locale)
        val needle = ("ø" + query).lowercase(locale)
        var position = 0
        var previous = -2
        var points = 0
        for (character in needle) {
            while (position < information.length && information[position] != character) position++
            if (position == information.length) break
            points += if (position == previous + 1) 3 else 1
            previous = position++
        }
        // Preserve the former search's consecutive-match bonus, threshold, and ten-result bound.
        return points.toFloat() / ((query.length + 1) * 3 - 2)
    }
}

/** Reads metadata only: constructing this index never instantiates or writes a Preference. */
internal class SettingsSearchIndex(
    private val context: Context,
    private val debugBuild: Boolean,
    private val fontsDisabled: Boolean,
) {
    private val locale = context.resources.configuration.locales[0]
    val entries: List<SettingsSearchEntry> = read()

    fun search(query: String): List<SettingsSearchEntry> = if (query.isEmpty()) emptyList() else
        entries.map { it to it.score(query, locale) }
            .filter { it.second > 0.3f }
            .sortedByDescending { it.second }
            .take(10)
            .map { it.first }

    fun find(key: String, screen: String?): SettingsSearchEntry? = entries.firstOrNull {
        it.key == key && it.screen == screen
    }

    private data class Parent(val depth: Int, val title: String?, val screen: String?, val excluded: Boolean)

    private fun read(): List<SettingsSearchEntry> = buildList {
        readScreen(R.xml.general_settings, emptyList(), this)
        add(SettingsSearchEntry(
            key = LANGUAGE_SETTING_KEY, screen = null, title = context.getString(R.string.settings_language_label),
            summary = null, breadcrumbs = "", entries = supportedAppLanguages(context.resources).values.joinToString(","),
        ))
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
        const val CONNECTED_APPS = "mcp_connected_apps"
        private const val ANDROID = "http://schemas.android.com/apk/res/android"
        private const val APP = "http://schemas.android.com/apk/res-auto"
    }
}
