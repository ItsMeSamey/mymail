package app.smallthings.email.feature.account.settings.impl.ui.general.components

import android.app.Activity
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.DefaultAvatarIconCatalog
import app.smallthings.email.feature.account.settings.impl.domain.usecase.ValidateAccountName
import app.smallthings.email.feature.account.settings.impl.domain.usecase.ValidateAvatarMonogram
import app.smallthings.email.feature.account.settings.impl.ui.general.AvatarEditorDraft
import app.smallthings.email.feature.account.settings.impl.ui.general.AvatarEditorSession
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.Event
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsValidator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.shadows.ShadowDialog
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.ToolbarIconAction

@Config(sdk = [28])
class AccountAvatarEditorSheetTest : RobolectricTest() {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()
    private val avatar = Avatar.Monogram(AccountIdFactory.create(), "AB")

    private fun mount(
        draft: AvatarEditorDraft,
        onChooseImage: (AvatarEditorDraft.Image) -> Unit = {},
        inspect: (AccountAvatarEditorSheet, View, MutableList<Event>) -> Unit,
    ) {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get().apply { setTheme(R.style.Theme_Legacy_Test) }
        controller.setup().visible().windowFocusChanged(true)
        val anchor = View(activity)
        activity.setContentView(anchor)
        val events = mutableListOf<Event>()
        val sheet = AccountAvatarEditorSheet(anchor, draft, listOf(Color.BLUE, Color.RED), DefaultAvatarIconCatalog(),
            GeneralSettingsValidator(ValidateAccountName(), ValidateAvatarMonogram()), onChooseImage, events::add, {})
        try {
            sheet.show()
            shadowOf(Looper.getMainLooper()).idle()
            val root = requireNotNull(ShadowDialog.getLatestDialog().window).decorView
            val impl = View::class.java.getMethod("getViewRootImpl").invoke(root)
            val window = Shadow.extract<ShadowViewRootImpl>(impl)
            window.callDispatchResized()
            window.callWindowFocusChanged(true)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(240))
            inspect(sheet, root, events)
        } finally {
            sheet.close()
            controller.pause().stop().destroy()
        }
    }

    @Test fun colorDraftCommitsThroughSaveAndRejectsChangesWhileSaving() {
        val draft = AvatarEditorDraft.Color(avatar, Color.BLUE)
        mount(draft) { sheet, root, events ->
            val choices = descendants(root).filterIsInstance<ToolbarIconAction>()
            val red = choices.single { it.contentDescription == "#FF0000" }
            val blue = choices.single { it.contentDescription == "#0000FF" }
            assertTrue(red.performClick())
            assertEquals(Color.RED, draft.selected)
            assertTrue(red.isSelected)
            assertTrue(events.isEmpty())
            val save = descendants(root).filterIsInstance<MaterialActionButton>().single { it.role == MaterialActionButton.Role.FILLED }
            save.performClick()
            assertEquals(listOf(Event.OnColorChange(Color.RED)), events)
            AvatarEditorSession().also { it.draft = draft; it.commit(draft) { } }
            sheet.bindDraft()
            assertFalse(blue.isEnabled)
            assertFalse(save.isEnabled)
            assertFalse(blue.performClick())
            assertEquals(Color.RED, draft.selected)
        }
    }

    @Test fun monogramValidationKeepsTheEditorAndCursor() {
        val draft = AvatarEditorDraft.Monogram(avatar, Color.BLUE, "AB")
        mount(draft) { sheet, root, events ->
            val editor = descendants(root).filterIsInstance<EditText>().single()
            val save = descendants(root).filterIsInstance<MaterialActionButton>().single { it.role == MaterialActionButton.Role.FILLED }
            editor.setText("LONG")
            assertFalse(save.isEnabled)
            editor.setText("xy")
            editor.setSelection(1)
            sheet.bindAppearance()
            assertEquals(1, editor.selectionStart)
            assertTrue(save.isEnabled)
            save.performClick()
            assertEquals(listOf(Event.OnAvatarChange(Avatar.Monogram(avatar.accountId, "XY"))), events)
        }
    }

    @Test fun iconChoicesKeepTheirArtworkAndSaveTheSelectedCatalogId() {
        val draft = AvatarEditorDraft.Icon(avatar, Color.BLUE, "person")
        mount(draft) { _, root, events ->
            val icons = descendants(root).filterIsInstance<ToolbarIconAction>()
            assertEquals(DefaultAvatarIconCatalog().all().size, icons.size)
            assertTrue(icons.all { it.drawable != null })
            val star = icons.single { it.contentDescription == "Star" }
            star.performClick()
            assertTrue(star.isSelected)
            assertEquals("star", draft.selection)
            descendants(root).filterIsInstance<MaterialActionButton>()
                .single { it.role == MaterialActionButton.Role.FILLED }.performClick()
            assertEquals(listOf(Event.OnAvatarChange(Avatar.Icon(avatar.accountId, "star"))), events)
        }
    }

    @Test fun imagePickerRetainsItsDraftAndMakesSelectionAvailableToSave() {
        val draft = AvatarEditorDraft.Image(avatar, Color.BLUE)
        val session = AvatarEditorSession().apply { this.draft = draft }
        var requests = 0
        mount(draft, onChooseImage = {
            assertSame(draft, it)
            requests++
            assertTrue(session.beginImageSelection(it))
        }) { sheet, root, events ->
            val buttons = descendants(root).filterIsInstance<MaterialActionButton>()
            val pick = buttons.single { it.role == MaterialActionButton.Role.TONAL }
            val save = buttons.single { it.role == MaterialActionButton.Role.FILLED }
            assertFalse(save.isEnabled)
            pick.performClick()
            sheet.bindDraft()
            assertEquals(1, requests)
            assertFalse(pick.isEnabled)
            session.finishImageSelection(null, pickerUnavailable = true)
            sheet.bindDraft()
            assertTrue(pick.isEnabled)
            assertFalse(save.isEnabled)
            assertTrue(session.beginImageSelection(draft))
            session.finishImageSelection(Uri.parse("android.resource://android/" + android.R.drawable.ic_menu_gallery))
            sheet.bindDraft()
            assertTrue(save.isEnabled)
            save.performClick()
            assertEquals(listOf(draft.toEvent()), events)
        }
    }

    private fun descendants(root: View): List<View> = listOf(root) + if (root is ViewGroup)
        (0 until root.childCount).flatMap { descendants(root.getChildAt(it)) } else emptyList()
}
