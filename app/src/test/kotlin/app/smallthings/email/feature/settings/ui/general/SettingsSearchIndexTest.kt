package app.smallthings.email.legacy.ui.settings.general

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class SettingsSearchIndexTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun oldAndNewAppAccessTermsFindOneConnectedAppsDestination() {
        val release = SettingsSearchIndex(context, debugBuild = false, fontsDisabled = false)
        val title = context.getString(app.smallthings.email.android.R.string.mcp_connected_apps)
        val entry = release.entries.single { it.title == title }
        for (term in listOf("Connected apps", "Connections", "Agent access")) {
            assertEquals(entry, release.search(term).single { it.key == entry.key })
        }
    }

    @Test fun releaseIndexExcludesDebugEvenWhenRuntimeTestVariantIsDebug() {
        val release = SettingsSearchIndex(context, debugBuild = false, fontsDisabled = false)
        val debug = SettingsSearchIndex(context, debugBuild = true, fontsDisabled = false)
        assertFalse(debug.entries.any { it.key == "sensitive_logging" })
        assertFalse(release.entries.any { it.key in GeneralSettingsActivity.DEBUG_PREFERENCE_KEYS })
        assertFalse(release.entries.any { it.screen == GeneralSettingsActivity.DEBUG_ROOT_KEY })
        assertNull(release.find("sensitive_logging", GeneralSettingsActivity.DEBUG_ROOT_KEY))
        assertTrue(release.search("sensitive logging").all { it.screen != GeneralSettingsActivity.DEBUG_ROOT_KEY })
    }

    @Test fun retiredDisplayLinksResolveToTheActualSurvivingSettings() {
        val index = SettingsSearchIndex(context, false, false)
        assertEquals("messagelist_preferences", index.find("messagelist_preview_lines", "display_preferences")?.screen)
        assertEquals("interaction_preferences", index.find("messageview_autofit_width", "display_preferences")?.screen)
        assertFalse(index.entries.any { it.key == "messageview_visible_refile_actions" || it.screen == "display_preferences" })
    }

    @Test fun disabledFontConfigurationExcludesItsWholeSubtree() {
        val available = SettingsSearchIndex(context, false, false)
        val disabled = SettingsSearchIndex(context, false, true)
        assertNotNull(available.find("font_size", "display_preferences"))
        assertNotNull(available.find("message_list_subject_font", "font_size"))
        assertFalse(disabled.entries.any { it.screen == "font_size" || it.key == "font_size" })
        assertTrue(disabled.entries.any { it.key == "theme" })
    }

    @Test fun metadataKeepsScreenTargetsAndOmitsRetiredQuietTimeWithoutPersistingPreferences() {
        val preferences = context.getSharedPreferences(context.packageName + "_preferences", Context.MODE_PRIVATE)
        val before = preferences.all
        val index = SettingsSearchIndex(context, false, false)
        val theme = requireNotNull(index.entries.firstOrNull { it.key == "theme" })
        assertNull(theme.screen)
        assertTrue(theme.breadcrumbs.isNotEmpty())
        assertNull(index.find("language", null))
        assertFalse(index.entries.any { it.key == "display_preferences" })
        assertFalse(index.entries.any { it.key == "global_preferences" })
        assertFalse(index.entries.any { it.key == "show_unified_inbox" || it.key == "accountlist_preferences" })
        assertFalse(index.entries.any { it.key == "quiet_time_starts" || it.key == "quiet_time_ends" })
        assertFalse(index.entries.any {
            it.key in setOf("show_starred_count", "messagelist_stars", "messageview_fixedwidth_font", "messageview_body_content_type")
        })
        assertFalse(index.entries.any { it.key == "messagelist_colorize_missing_contact_pictures" })
        assertTrue(index.entries.any { it.key == "messagelist_show_contact_picture" })
        assertNull(index.find("drawerExpandAllFolder", "display_preferences"))
        assertEquals(before, preferences.all)
    }

    @Test fun nativeRankKeepsThresholdStableTiesAndTenResultBound() {
        val rows = listOf("øthaeme", "øtheme", "øunrelated") + List(12) { "øtheme" }
        val ends = rows.runningFold(0) { offset, row -> offset + row.length }.drop(1).toIntArray()
        val catalog = rows.joinToString("")
        assertArrayEquals(intArrayOf(1, 3, 4, 5, 6, 7, 8, 9, 10, 11),
            SettingsSearchNative.rankV1(catalog, ends, "øtheme", 5))
        assertArrayEquals(intArrayOf(), SettingsSearchNative.rankV1(catalog, ends, "øzzzz", 4))
        assertTrue(SettingsSearchIndex(context, true, false).search("").isEmpty())
    }

    @Test fun nativeRankReceivesWholePlatformFoldAndRawUtf16() {
        val latin = Locale.forLanguageTag("tr")
        val rows = listOf("øİ", "øI", "ø\uFFFD", "ø\uD800").map { it.lowercase(latin) }
        val ends = rows.runningFold(0) { offset, row -> offset + row.length }.drop(1).toIntArray()
        val catalog = rows.joinToString("")
        assertArrayEquals(intArrayOf(1), SettingsSearchNative.rankV1(catalog, ends, "øI".lowercase(latin), 1))
        assertArrayEquals(intArrayOf(3), SettingsSearchNative.rankV1(catalog, ends, "ø\uD800".lowercase(latin), 1))
        assertArrayEquals(intArrayOf(), SettingsSearchNative.rankV1(catalog, intArrayOf(2, 1), "øi", 1))
    }

    @Test fun oldHistoryKeysReadWithoutWritingAndKeepFiveEntryOrder() {
        val preferences = context.getSharedPreferences("preferenceSearch", Context.MODE_PRIVATE)
        preferences.edit().clear().putInt("history_size", 2).putString("history_0", "theme")
            .putString("history_1", "sync").putString("unrelated", "kept").commit()
        val before = preferences.all
        val history = SettingsSearchHistory(context)
        assertEquals(listOf("theme", "sync"), history.read())
        assertEquals(before, preferences.all)
        history.remember("sync")
        assertEquals(before, preferences.all)
        for (value in listOf("one", "two", "three", "four")) history.remember(value)
        assertEquals(listOf("four", "three", "two", "one", "theme"), history.read())
        assertEquals("kept", preferences.getString("unrelated", null))
    }

    @Test fun nativeHistoryReadsSparseSlotsWithoutNormalizingStoredTerms() {
        val preferences = context.getSharedPreferences("preferenceSearch", Context.MODE_PRIVATE)
        preferences.edit().clear().putInt("history_size", 99)
            .putString("history_0", "").putString("history_1", "theme")
            .putString("history_3", " ").putString("history_4", "theme")
            .putString("history_5", "out of range").commit()
        val before = preferences.all
        val history = SettingsSearchHistory(context)
        assertEquals(listOf("theme", " ", "theme"), history.read())
        history.remember("theme")
        assertEquals(before, preferences.all)
        history.remember("THEME")
        assertEquals(listOf("THEME", "theme", " ", "theme"), history.read())
        assertEquals(4, preferences.getInt("history_size", 0))
        assertFalse(preferences.contains("history_4"))
        assertEquals("out of range", preferences.getString("history_5", null))
    }

    @Test fun nativeHistoryReusesOriginalStringsAndDoesNotFoldOrReplaceUtf16() {
        val malformed = String(charArrayOf(0xd800.toChar()))
        val duplicate = String(charArrayOf(0xd800.toChar()))
        val replacement = "\uFFFD"
        val slots = arrayOf<String?>(null, "", malformed, replacement)
        val read = checkNotNull(SettingsSearchNative.historyV1(slots, null))
        assertSame(malformed, read[0])
        assertSame(replacement, read[1])
        assertNull(SettingsSearchNative.historyV1(slots, duplicate))
        val insert = " "
        val remembered = checkNotNull(SettingsSearchNative.historyV1(slots, insert))
        assertSame(insert, remembered[0])
        assertSame(malformed, remembered[1])
        assertSame(replacement, remembered[2])
    }

    @Test fun emptyRememberAndExplicitClearDoNotReadOldHistoryValues() {
        val preferences = context.getSharedPreferences("preferenceSearch", Context.MODE_PRIVATE)
        preferences.edit().clear().putString("history_size", "wrong type").putInt("history_2", 42).commit()
        val history = SettingsSearchHistory(context)
        history.remember("")
        assertEquals("wrong type", preferences.getString("history_size", null))
        history.clear()
        assertEquals(0, preferences.getInt("history_size", -1))
        assertFalse(preferences.contains("history_2"))
    }

    @Test fun clearingHistoryDoesNotTouchSettingsOrOtherStoredValues() {
        val preferences = context.getSharedPreferences("preferenceSearch", Context.MODE_PRIVATE)
        preferences.edit().clear().putInt("history_size", 1).putString("history_0", "theme")
            .putBoolean("unrelated", true).commit()
        SettingsSearchHistory(context).clear()
        assertEquals(0, preferences.getInt("history_size", -1))
        assertFalse(preferences.contains("history_0"))
        assertTrue(preferences.getBoolean("unrelated", false))
    }
}
