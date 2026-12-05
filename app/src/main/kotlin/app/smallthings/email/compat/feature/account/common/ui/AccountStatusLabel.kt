package app.smallthings.email.compat.feature.account.common.ui

import android.content.Context
import android.util.TypedValue
import androidx.core.widget.TextViewCompat
import org.smallthingz.ui.NativeRichTextView
import kotlin.math.roundToInt

internal fun accountStatusLabel(context: Context) = NativeRichTextView(context).apply {
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
    val lineHeightPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 28f, resources.displayMetrics)
    TextViewCompat.setLineHeight(this, lineHeightPx.roundToInt())
}
