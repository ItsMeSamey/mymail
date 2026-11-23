package app.smallthings.email.compat.core.ui.nativeui.common.resources

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.SpannedString
import androidx.annotation.StringRes

private const val PLACE_HOLDER = "{placeHolder}"

/** Formats one styled argument without flattening its spans into an ordinary String. */
fun annotatedStringResource(context: Context, @StringRes id: Int, argument: CharSequence): SpannedString {
    val text = context.getString(id, PLACE_HOLDER)
    val start = text.indexOf(PLACE_HOLDER)
    require(start != -1) { "String resource must contain one string formatting argument" }
    return SpannedString(
        SpannableStringBuilder()
            .append(text, 0, start)
            .append(argument)
            .append(text, start + PLACE_HOLDER.length, text.length),
    )
}
