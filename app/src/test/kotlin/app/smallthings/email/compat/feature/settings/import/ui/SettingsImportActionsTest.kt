package app.smallthings.email.compat.feature.settings.import.ui

import android.view.View
import androidx.activity.ComponentActivity
import androidx.recyclerview.widget.RecyclerView
import org.smallthingz.ui.SettingsToggleRow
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class SettingsImportActionsTest {
    @get:Rule val visible = RobolectricVisibleWindowRule()

    @Test fun selectionAndImportStayWithTheOwnerAndRetireOnClose() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().visible().use { host ->
            val activity = host.get()
            activity.setTheme(R.style.Theme_Email_Light)
            val events = mutableListOf<String>()
            val view = NativeSettingsImportView(activity, { events += "pick" }, { events += "import" },
                { events += "close" }, { events += "select-$it" })
            activity.setContentView(view)
            val model = SettingsImportUiModel()
            view.render(model)
            val pick = view.findViewById<View>(R.id.settings_import_pick_document_button)
            val apply = view.findViewById<View>(R.id.settings_import_import_button)
            assertTrue(pick.performClick())
            assertFalse(apply.performClick())
            model.initializeSettingsList(listOf(SettingsListItem.Account(4, "Fixture")))
            view.render(model)
            val width = View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY)
            val height = View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY)
            view.measure(width, height)
            view.layout(0, 0, 480, 800)
            val list = view.findViewById<RecyclerView>(R.id.settings_import_list)
            val row = requireNotNull(list.findViewHolderForAdapterPosition(0)).itemView as android.view.ViewGroup
            val toggle = (0 until row.childCount).map(row::getChildAt).filterIsInstance<SettingsToggleRow>().single()
            assertTrue(toggle.performClick())
            assertTrue(apply.performClick())
            model.showImportingProgress()
            view.render(model)
            assertFalse(apply.performClick())
            model.setSettingsListState(0, ImportStatus.IMPORT_SUCCESS)
            model.updateCloseButtonAndImportStatusText()
            view.render(model)
            val close = view.findViewById<View>(R.id.settings_import_close_button)
            assertTrue(close.performClick())
            view.close()
            assertFalse(close.performClick())
            assertEquals(listOf("pick", "select-0", "import", "close"), events)
        }
    }
}
