package app.smallthings.email.compat.feature.account.common.ui

import kotlin.math.roundToInt
import android.util.TypedValue
import org.smallthingz.ui.NativeRichTextView
import app.smallthings.email.core.ui.nativeui.mailTextMetrics

internal fun NativeRichTextView.bindAccountStatusTypography() {
    val metrics = mailTextMetrics(context, 20f, 28f)
    setTextSize(TypedValue.COMPLEX_UNIT_PX, metrics.fontSizePx)
    setLineHeight(metrics.lineHeightPx.roundToInt())
}
