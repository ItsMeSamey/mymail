package app.smallthingz.bettermail

import android.os.Looper
import androidx.core.view.allViews
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import smallthingz.ui.components.NativeSettingsRow
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-mdpi")
class AccountRefreshNavigationTest {
    @Test fun backAndSaveReturnToIncomingServerWithoutOpeningTheEditor() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        try {
            val owner = controller.get()
            fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            fun row(title: String) = owner.window.decorView.allViews.filterIsInstance<NativeSettingsRow>()
                .single { it.isShown && it.titleView.text.toString() == title }
            fun tap(title: String) {
                assertTrue(row(title).performClick())
                settle()
            }
            settle()
            val host = "imap.example.invalid"
            val user = "fixture@example.invalid"
            val account = JSONObject().put("host", host).put("user", user)
            owner.model.javaClass.getDeclaredField("records").apply { isAccessible = true }
                .set(owner.model, listOf(account))
            owner.model.settingsIndex = 0
            val prefs = MailAccountPreferences(owner, host, user)
            prefs.refreshMinutes = 15
            owner.serverSettings()
            settle()
            tap("Incoming server")
            tap("Auto-refresh")
            tap("30 minutes")
            owner.onBackPressedDispatcher.onBackPressed()
            settle()
            assertEquals("incoming-server", owner.model.route)
            assertEquals(15, prefs.refreshMinutes)
            assertFalse(owner.toolbar.menu.hasVisibleItems())
            tap("Auto-refresh")
            tap("30 minutes")
            val menu = owner.toolbar.menu
            assertTrue(menu.performIdentifierAction(menu.getItem(0).itemId, 0))
            settle()
            assertEquals("incoming-server", owner.model.route)
            assertEquals("30 minutes", row("Auto-refresh").valueView.text.toString())
            assertFalse(owner.toolbar.menu.hasVisibleItems())
            tap("Change password")
            assertTrue(owner.toolbar.menu.hasVisibleItems())
            owner.onBackPressedDispatcher.onBackPressed()
            settle()
            assertEquals("servers", owner.model.route)
        } finally { controller.pause().stop().destroy() }
    }
}
