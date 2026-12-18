package app.smallthings.email.legacy.ui.compose

import android.content.res.ColorStateList
import android.os.Build
import android.widget.EditText
import app.smallthings.email.core.ui.theme.api.nativeTextStateColors
import org.smallthingz.ui.NativeSemanticPalette

/** Paint only. The existing editor keeps its buffer, spans, cursor, listeners and IME contract. */
internal fun EditText.bindNativeComposerPalette(palette: NativeSemanticPalette) {
    setTextColor(nativeTextStateColors(palette.onSurface, palette.pageDisabledContent))
    setHintTextColor(ColorStateList.valueOf(palette.onSurfaceVariant))
    setLinkTextColor(nativeTextStateColors(palette.primary, palette.pageDisabledContent))
    highlightColor = palette.pageSelection

    // Same public chrome API used by pinned NativeControls.tintEditorChrome. API 28 keeps its
    // construction-theme cursor/handles, whose host colorAccent is mapped to native primary.
    if (Build.VERSION.SDK_INT >= 29) {
        textCursorDrawable?.mutate()?.let { it.setTint(palette.primary); textCursorDrawable = it }
        textSelectHandle?.mutate()?.let { it.setTint(palette.primary); setTextSelectHandle(it) }
        textSelectHandleLeft?.mutate()?.let { it.setTint(palette.primary); setTextSelectHandleLeft(it) }
        textSelectHandleRight?.mutate()?.let { it.setTint(palette.primary); setTextSelectHandleRight(it) }
    }
}
