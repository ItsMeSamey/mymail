package app.smallthings.email.legacy.ui.compose

import android.content.res.ColorStateList
import android.os.Build
import android.widget.EditText
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import smallthingz.ui.controls.ControlStyle

/** Paint only. The existing editor keeps its buffer, spans, cursor, listeners and IME contract. */
internal fun EditText.bindNativeComposerPalette(ui: ReverbUiEnvironment) {
    val palette = ui.colors.pageControls
    val controls = ControlStyle(context, palette)
    setTextColor(controls.foregroundStates(normal = palette.content, selected = palette.content))
    setHintTextColor(ColorStateList.valueOf(palette.muted))
    setLinkTextColor(controls.foregroundStates(normal = palette.accent, selected = palette.accent))
    highlightColor = palette.selection

    // Retain the original editor background and padding; repaint its existing stateful chrome.
    backgroundTintList = ColorStateList(
        arrayOf(
            intArrayOf(-android.R.attr.state_enabled),
            intArrayOf(android.R.attr.state_focused),
            intArrayOf(),
        ),
        intArrayOf(palette.outline, palette.accent, palette.outline),
    )
    // Same public chrome API used by pinned NativeControls.tintEditorChrome. API 28 keeps its
    // construction-theme cursor/handles, whose host colorAccent is mapped to native primary.
    if (Build.VERSION.SDK_INT >= 29) {
        textCursorDrawable?.mutate()?.let { it.setTint(palette.accent); textCursorDrawable = it }
        textSelectHandle?.mutate()?.let { it.setTint(palette.accent); setTextSelectHandle(it) }
        textSelectHandleLeft?.mutate()?.let { it.setTint(palette.accent); setTextSelectHandleLeft(it) }
        textSelectHandleRight?.mutate()?.let { it.setTint(palette.accent); setTextSelectHandleRight(it) }
    }
}
