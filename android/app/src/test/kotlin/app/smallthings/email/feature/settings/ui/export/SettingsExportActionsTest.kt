package app.smallthings.email.legacy.ui.settings.export

import android.view.View
import androidx.activity.ComponentActivity
import androidx.core.view.descendants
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
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.SettingsToggleRow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class SettingsExportActionsTest {
    @get:Rule val visible = RobolectricVisibleWindowRule()

    @Test fun exportWireOrdinals() {
        assertEquals("DISABLED ENABLED INVISIBLE GONE", ButtonState.entries.joinToString(" ") { it.name })
        assertEquals("HIDDEN PROGRESS EXPORT_SUCCESS EXPORT_FAILURE", StatusText.entries.joinToString(" ") { it.name })
    }

    @Test fun selectionExportAndShare() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().visible().use { host ->
            val activity = host.get()
            activity.setTheme(R.style.Theme_Email_Light)
            val events = mutableListOf<SettingsExportContract.Event>()
            val view = NativeSettingsExportView(activity) { events += it }
            activity.setContentView(view)
            val state = SettingsExportContract.State(
                settingsList = listOf(
                    SettingsListItem.GeneralSettings(),
                    SettingsListItem.Account(17, "Example", "example@example.org"),
                ),
            )
            view.render(state)
            view.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 480, 800)
            val row = view.descendants.filterIsInstance<SettingsToggleRow>().last()
            val actions = view.descendants.filterIsInstance<MaterialActionButton>().toList()
            assertTrue(row.performClick())
            assertTrue(actions.first().performClick())
            view.render(state.copy(isProgressVisible = true, isSettingsListEnabled = false, statusText = StatusText.PROGRESS))
            assertFalse(actions.first().performClick())
            view.render(state.copy(isShareButtonVisible = true, statusText = StatusText.EXPORT_SUCCESS))
            assertTrue(actions.last().performClick())
            view.close()
            assertFalse(actions.last().performClick())
            assertEquals(listOf(SettingsExportContract.Event.OnSettingsItemSelectionChange("17", false),
                SettingsExportContract.Event.OnExportClick, SettingsExportContract.Event.OnShareClick), events)
        }
    }
}
