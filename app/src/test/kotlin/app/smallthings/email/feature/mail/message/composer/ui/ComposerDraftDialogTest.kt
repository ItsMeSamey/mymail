package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.content.DialogInterface.BUTTON_NEGATIVE
import android.content.DialogInterface.BUTTON_NEUTRAL
import android.content.DialogInterface.BUTTON_POSITIVE
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.Editable
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.ContextThemeWrapper
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.legacy.ui.compose.ComposerDraftDialog.Decision
import app.smallthings.email.legacy.ui.compose.ComposerDraftDialog.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import org.smallthingz.ui.NativeWindowBackdrop

class ComposerDraftDialogTest {
    @Test
    fun toolbarOriginsUseTopAndSystemBackKeepsBottom() {
        val top = app.smallthings.email.core.ui.dialog.NativeSheetEdge.TOP
        val bottom = app.smallthings.email.core.ui.dialog.NativeSheetEdge.BOTTOM
        Kind.values().forEach { assertEquals(top, it.entryEdge(true)) }
        assertEquals(top, Kind.CONFIRM_DISCARD.entryEdge(false))
        assertEquals(bottom, Kind.SAVE_OR_DISCARD.entryEdge(false))
        assertEquals(bottom, Kind.DISCARD_WITHOUT_DRAFT_FOLDER.entryEdge(false))
    }

    @Test
    fun discardChangesOnAnExistingDraftPreservesTheSavedMessage() {
        val kind = Kind.SAVE_OR_DISCARD
        assertEquals(R.string.save_or_discard_draft_message_changes, kind.message(41L))
        assertEquals(Decision.KEEP_SAVED_DRAFT, kind.decision(BUTTON_NEGATIVE, 41L))
        assertEquals(Decision.SAVE, kind.decision(BUTTON_POSITIVE, 41L))
        assertNull(kind.decision(BUTTON_NEUTRAL, 41L))
    }

    @Test
    fun newDraftOffersExplicitSaveAndDiscard() {
        val kind = Kind.SAVE_OR_DISCARD
        assertEquals(R.string.save_or_discard_draft_message_instructions_fmt, kind.message(null))
        assertEquals(Decision.DISCARD, kind.decision(BUTTON_NEGATIVE, null))
        assertEquals(Decision.SAVE, kind.decision(BUTTON_POSITIVE, null))
    }

    @Test
    fun cancellationNeverDiscardsInEitherConfirmation() {
        assertNull(Kind.CONFIRM_DISCARD.decision(BUTTON_NEGATIVE, 41L))
        assertNull(Kind.DISCARD_WITHOUT_DRAFT_FOLDER.decision(BUTTON_NEGATIVE, null))
        assertEquals(Decision.DISCARD, Kind.CONFIRM_DISCARD.decision(BUTTON_POSITIVE, 41L))
        assertEquals(Decision.DISCARD_WITH_NOTICE, Kind.DISCARD_WITHOUT_DRAFT_FOLDER.decision(BUTTON_POSITIVE, null))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NativeComposerPaletteTest {
    private fun context(): Context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext(), android.R.style.Theme_Material_Light_NoActionBar,
    )

    @Test
    fun `palette changes preserve editable identity authored spans selection and IME configuration`() {
        val context = context()
        val editor = EditText(context)
        editor.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        editor.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        editor.hint = "Draft"
        editor.setText("Draft body")
        val buffer = editor.text
        val authoredInk = ForegroundColorSpan(Color.MAGENTA)
        buffer.setSpan(authoredInk, 1, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or Spanned.SPAN_COMPOSING)
        editor.setSelection(2, 7)
        val background = editor.background
        val padding = listOf(editor.paddingLeft, editor.paddingTop, editor.paddingRight, editor.paddingBottom)
        val originalType = editor.inputType
        val originalOptions = editor.imeOptions
        var textChanges = 0
        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { textChanges++ }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        repeat(2) { editor.bindNativeComposerPalette(context.nativeSemanticPalette()) }
        assertSame(buffer, editor.text)
        assertEquals("Draft body", editor.text.toString())
        assertEquals(1, buffer.getSpanStart(authoredInk))
        assertEquals(5, buffer.getSpanEnd(authoredInk))
        assertEquals(Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or Spanned.SPAN_COMPOSING, buffer.getSpanFlags(authoredInk))
        assertEquals(Color.MAGENTA, authoredInk.foregroundColor)
        assertEquals(2, editor.selectionStart)
        assertEquals(7, editor.selectionEnd)
        assertEquals(0, textChanges)
        assertEquals(originalType, editor.inputType)
        assertEquals(originalOptions, editor.imeOptions)
        assertEquals("Draft", editor.hint.toString())
        assertSame(background, editor.background)
        assertEquals(padding, listOf(editor.paddingLeft, editor.paddingTop, editor.paddingRight, editor.paddingBottom))
    }

    @Test
    fun `retained editor uses native disabled ink hint selection and link roles`() {
        val context = context()
        val editor = EditText(context)
        val palette = context.nativeSemanticPalette()
        editor.bindNativeComposerPalette(palette)
        assertEquals(palette.onSurface, editor.currentTextColor)
        assertEquals(palette.onSurfaceVariant, editor.currentHintTextColor)
        assertEquals(palette.pageSelection, editor.highlightColor)
        assertEquals(palette.primary, editor.linkTextColors.defaultColor)
        editor.isEnabled = false
        assertEquals(palette.pageDisabledContent, editor.currentTextColor)
        assertEquals(palette.pageDisabledContent, editor.linkTextColors.getColorForState(editor.drawableState, 0))
        editor.isEnabled = true
        assertEquals(palette.onSurface, editor.currentTextColor)
    }

    @Test
    @Config(sdk = [29])
    fun `cursor and three selection handles keep their drawables and take the window accent`() {
        class TintProbe : ColorDrawable(Color.WHITE) {
            var ink: Int? = null
            override fun setTint(tintColor: Int) {
                ink = tintColor
                super.setTint(tintColor)
            }
        }
        val context = context()
        val editor = EditText(context)
        val cursor = TintProbe()
        val handle = TintProbe()
        val left = TintProbe()
        val right = TintProbe()
        editor.textCursorDrawable = cursor
        editor.setTextSelectHandle(handle)
        editor.setTextSelectHandleLeft(left)
        editor.setTextSelectHandleRight(right)

        val palette = context.nativeSemanticPalette()
        editor.bindNativeComposerPalette(palette)
        listOf(cursor, handle, left, right).forEach { assertEquals(palette.primary, it.ink) }
        assertSame(cursor, editor.textCursorDrawable)
        assertSame(handle, editor.textSelectHandle)
        assertSame(left, editor.textSelectHandleLeft)
        assertSame(right, editor.textSelectHandleRight)
    }

    @Test
    fun `content host reaches all four retained editors without repainting unrelated content`() {
        val context = context()
        val host = NativeComposerContentView(context)
        val column = LinearLayout(context)
        host.addView(column)
        val ids = intArrayOf(R.id.message_content, R.id.upper_signature, R.id.quoted_text, R.id.lower_signature)
        val editors = ids.map { id ->
            EditText(context).apply { this.id = id; setText("retained"); setSelection(3); column.addView(this) }
        }
        val unowned = FrameLayout(context).apply {
            id = R.id.quoted_html
            background = ColorDrawable(Color.MAGENTA)
        }
        val unownedBackground = unowned.background
        column.addView(unowned)
        val buffers = editors.map { it.text }
        ReflectionHelpers.callInstanceMethod<Unit>(host, "onFinishInflate")
        host.dispatchConfigurationChanged(Configuration(context.resources.configuration))
        val palette = context.nativeSemanticPalette()
        assertTrue(host.background is NativeWindowBackdrop)
        editors.forEachIndexed { index, editor ->
            assertSame(buffers[index], editor.text)
            assertEquals("retained", editor.text.toString())
            assertEquals(3, editor.selectionStart)
            assertEquals(palette.onSurface, editor.currentTextColor)
            assertEquals(palette.pageSelection, editor.highlightColor)
        }
        assertSame(unownedBackground, unowned.background)
    }
}
