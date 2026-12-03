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

    @Test fun consecutiveFuzzyMatchRankingAndBoundRemainCompatible() {
        val entry = SettingsSearchEntry("theme", "display_preferences", "Theme", null, "Settings > Display", null)
        assertEquals(1f, entry.score("theme", Locale.ENGLISH), 0.0001f)
        assertEquals(0.8f, entry.score("thm", Locale.ENGLISH), 0.0001f)
        assertTrue(entry.score("zzzz", Locale.ENGLISH) <= 0.3f)
        assertEquals(0f, entry.score("", Locale.ENGLISH), 0f)
        assertTrue(SettingsSearchIndex(context, true, false).search("s").size <= 10)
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
