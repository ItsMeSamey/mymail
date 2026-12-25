package app.smallthings.email.compat.feature.widget.unread

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.smallthingz.ui.SettingsActionRow
import org.smallthingz.ui.SettingsToggleRow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class WidgetConfigurationViewTest {
    @get:Rule val visible = RobolectricVisibleWindowRule()

    @Test fun folderActionFollowsTheConfiguredAccountAndFolderSwitch() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().visible().use { host ->
            val activity = host.get()
            activity.setTheme(R.style.Theme_Email_Light)
            val events = mutableListOf<String>()
            val view = WidgetConfigurationView(activity, { events += "account" }, { events += "count-$it" },
                { events += "folder" })
            activity.setContentView(view)
            val group = view.getChildAt(0) as ViewGroup
            val controls = (0 until group.childCount).map(group::getChildAt)
            val (account, folder) = controls.filterIsInstance<SettingsActionRow>()
            val count = controls.filterIsInstance<SettingsToggleRow>().single()
            view.bind("", false, false, "")
            assertTrue(account.performClick())
            assertFalse(folder.performClick())
            view.bind("Fixture", true, false, "")
            assertTrue(count.performClick())
            assertFalse(folder.performClick())
            view.bind("Fixture", true, true, "Fixture folder")
            assertTrue(folder.performClick())
            view.close()
            folder.performClick()
            assertEquals(listOf("account", "count-true", "folder"), events)
        }
    }
}
