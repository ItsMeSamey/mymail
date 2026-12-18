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

    @Test fun importWireOrdinalsAndMixedActionPriority() {
        assertEquals("DISABLED ENABLED INVISIBLE GONE", ButtonState.entries.joinToString(" ") { it.name })
        assertEquals("OK LATER", CloseButtonLabel.entries.joinToString(" ") { it.name })
        assertEquals("NOT_AVAILABLE NOT_SELECTED IMPORT_SUCCESS IMPORT_SUCCESS_PASSWORD_REQUIRED " +
            "IMPORT_SUCCESS_AUTHORIZATION_REQUIRED IMPORT_FAILURE", ImportStatus.entries.joinToString(" ") { it.name })
        assertEquals("HIDDEN IMPORTING_PROGRESS IMPORT_SUCCESS IMPORT_SUCCESS_PASSWORD_REQUIRED " +
            "IMPORT_SUCCESS_AUTHORIZATION_REQUIRED IMPORT_SUCCESS_PASSWORD_AND_AUTHORIZATION_REQUIRED " +
            "IMPORT_READ_FAILURE IMPORT_PARTIAL_FAILURE IMPORT_FAILURE PASSWORD_SAVE_FAILURE IMPORT_INTERRUPTED",
            StatusText.entries.joinToString(" ") { it.name })

        val model = SettingsImportUiModel()
        model.initializeSettingsList(List(3) { SettingsListItem.Account(it, "Fixture") })
        model.showImportingProgress()
        model.toggleSettingsListItemSelection(0)
        assertEquals(ButtonState.INVISIBLE, model.importButton)
        model.setSettingsListState(0, ImportStatus.IMPORT_FAILURE)
        model.setSettingsListState(1, ImportStatus.IMPORT_SUCCESS_PASSWORD_REQUIRED)
        model.setSettingsListState(2, ImportStatus.IMPORT_SUCCESS_AUTHORIZATION_REQUIRED)
        model.updateCloseButtonAndImportStatusText()
        assertEquals(StatusText.IMPORT_SUCCESS_PASSWORD_AND_AUTHORIZATION_REQUIRED, model.statusText)
        assertEquals(CloseButtonLabel.LATER, model.closeButtonLabel)
        assertEquals(listOf(false, true, true), model.settingsList.map { it.enabled })
        assertTrue(model.wasAccountImportSuccessful)
        model.setSettingsListState(1, ImportStatus.IMPORT_SUCCESS)
        model.setSettingsListState(2, ImportStatus.IMPORT_SUCCESS)
        model.updateCloseButtonAndImportStatusText()
        assertEquals(StatusText.IMPORT_PARTIAL_FAILURE, model.statusText)
        assertEquals(CloseButtonLabel.OK, model.closeButtonLabel)
    }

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
