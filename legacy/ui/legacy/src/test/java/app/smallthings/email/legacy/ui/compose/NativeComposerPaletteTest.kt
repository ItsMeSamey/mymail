package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.Editable
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.ContextThemeWrapper
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import smallthingz.ui.controls.ControlStyle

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
        repeat(2) { editor.bindNativeComposerPalette(context.reverbUiEnvironment()) }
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
        val ui = context.reverbUiEnvironment()
        val palette = ui.colors.pageControls
        editor.bindNativeComposerPalette(ui)
        assertEquals(palette.content, editor.currentTextColor)
        assertEquals(palette.muted, editor.currentHintTextColor)
        assertEquals(palette.selection, editor.highlightColor)
        assertEquals(palette.accent, editor.linkTextColors.defaultColor)
        editor.isEnabled = false
        val expected = ControlStyle(context, palette)
            .foregroundStates(normal = palette.content, selected = palette.content)
        assertEquals(expected.getColorForState(editor.drawableState, expected.defaultColor), editor.currentTextColor)
        editor.isEnabled = true
        assertEquals(palette.content, editor.currentTextColor)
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
        val divider = View(context)
        column.addView(divider)
        val buffers = editors.map { it.text }
        ReflectionHelpers.callInstanceMethod<Unit>(host, "onFinishInflate")
        host.dispatchConfigurationChanged(Configuration(context.resources.configuration))
        val palette = context.reverbUiEnvironment().colors.pageControls
        editors.forEachIndexed { index, editor ->
            assertSame(buffers[index], editor.text)
            assertEquals("retained", editor.text.toString())
            assertEquals(3, editor.selectionStart)
            assertEquals(palette.content, editor.currentTextColor)
            assertEquals(palette.selection, editor.highlightColor)
        }
        assertSame(unownedBackground, unowned.background)
        assertEquals(context.reverbUiEnvironment().colors.border, (divider.background as ColorDrawable).color)
    }
}
