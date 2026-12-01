package app.smallthings.email.compat.core.ui.nativeui.common.text

import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.SpannedString
import android.text.style.StyleSpan

/** Returns immutable Android styled text with the entire string in bold. */
fun String.bold(): SpannedString {
    val text = SpannableString(this)
    text.setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    return SpannedString(text)
}
