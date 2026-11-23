package app.smallthings.email.legacy.ui.helper

import android.content.Context
import android.util.AttributeSet
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView

/**
 * Return the baseline of the last line of text, instead of TextView's default of the first line.
 */
// Source: https://stackoverflow.com/a/62419876
class BottomBaselineTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : NativeXmlTextView(context, attrs) {

    override fun getBaseline(): Int {
        val layout = layout ?: return super.getBaseline()
        val baselineOffset = super.getBaseline() - layout.getLineBaseline(0)
        return baselineOffset + layout.getLineBaseline(layout.lineCount - 1)
    }
}
