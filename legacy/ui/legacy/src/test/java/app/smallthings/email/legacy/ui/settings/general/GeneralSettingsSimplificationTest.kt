package app.smallthings.email.legacy.ui.settings.general

import android.app.Application
import android.content.Context
import androidx.preference.PreferenceFragmentCompat
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.legacy.ui.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class GeneralSettingsSimplificationTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `current XML indexes moved controls only in Interactions and excludes retired global controls`() {
        val index = SettingsSearchIndex(context, debugBuild = false, fontsDisabled = false)
        assertNotNull(index.find("privacy_incognito_keyboard", "interaction_preferences"))
        assertNotNull(index.find("notification_actions_settings", "interaction_preferences"))
        val removed = setOf(
            "privacy_hide_useragent", "privacy_hide_timezone", "client_id_preset_key",
            "quiet_time_enabled", "disable_notifications_during_quiet_time", "quiet_time_starts", "quiet_time_ends",
            "lock_screen_notification_visibility", "notification_summary_delete", "notification_show_contact_picture",
            "show_compose_button", "messagelist_change_contact_name_color", "messagelist_contact_name_color",
        )
        assertFalse(index.entries.any { it.key in removed })
        assertFalse(index.entries.any { it.screen in setOf("notification_preferences", "privacy_preferences") })
        assertFalse(index.entries.any { it.key in GeneralSettingsActivity.DEBUG_PREFERENCE_KEYS })
    }

    @Test
    fun `old initial and restored roots resolve to a real current settings screen`() {
        val roots = mutableSetOf<String>()
        context.resources.getXml(R.xml.general_settings).use { parser ->
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG && parser.name == "PreferenceScreen") {
                    parser.getAttributeValue("http://schemas.android.com/apk/res/android", "key")?.let(roots::add)
                }
                parser.next()
            }
        }
        for (retired in listOf("notification_preferences", "privacy_preferences")) {
            assertFalse(retired in roots)
            val restoredRoot = requireNotNull(canonicalGeneralSettingsRoot(retired))
            assertTrue(restoredRoot in roots)
            val fragment = GeneralSettingsFragment.create(retired)
            assertEquals(restoredRoot, fragment.requireArguments().getString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT))
        }
        assertEquals("debug_preferences", canonicalGeneralSettingsRoot("debug_preferences"))
        assertEquals(null, canonicalGeneralSettingsRoot(null))
        assertEquals("unknown", canonicalGeneralSettingsRoot("unknown"))
    }
}
