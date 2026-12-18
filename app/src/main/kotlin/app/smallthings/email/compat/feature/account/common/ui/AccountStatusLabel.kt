package app.smallthings.email.compat.feature.account.common.ui

import android.util.TypedValue
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.NativeSurfaceMaterial

internal fun NativeRichTextView.bindAccountStatusTypography() {
    val metrics = NativeSurfaceMaterial.textMetrics(context, 20f, 28f)
    setTextSize(TypedValue.COMPLEX_UNIT_PX, metrics.sizePx)
    setLineHeight(metrics.lineHeightPx)
}
