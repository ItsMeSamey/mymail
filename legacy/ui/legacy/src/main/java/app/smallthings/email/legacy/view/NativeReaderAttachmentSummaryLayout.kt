package app.smallthings.email.legacy.view

import android.content.Context
import android.text.Layout
import android.text.TextUtils
import android.util.AttributeSet
import android.widget.LinearLayout
import android.widget.TextView
import app.smallthings.email.legacy.ui.R
import kotlin.math.ceil

/** Move the attachment action below its label when inline space would hide the summary. */
class NativeReaderAttachmentSummaryLayout(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    private lateinit var summary: TextView
    private lateinit var action: TextView

    override fun onFinishInflate() {
        super.onFinishInflate()
        summary = findViewById(R.id.attachment_summary_text)
        action = findViewById(R.id.view_all_attachments)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec) - paddingStart - paddingEnd
        val stacked = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && available < preferredWidth()
        if (stacked != (orientation == VERTICAL)) {
            orientation = if (stacked) VERTICAL else HORIZONTAL
            summary.layoutParams = (summary.layoutParams as LayoutParams).apply {
                width = if (stacked) LayoutParams.MATCH_PARENT else 0
                weight = if (stacked) 0f else 1f
            }
            summary.setSingleLine(!stacked)
            summary.maxLines = if (stacked) 2 else 1
            summary.ellipsize = if (stacked) TextUtils.TruncateAt.END else TextUtils.TruncateAt.MIDDLE
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun preferredWidth(): Int {
        val summaryText = Layout.getDesiredWidth(summary.text, summary.paint).coerceAtMost(summary.textSize * 6)
        val summaryWidth = ceil(summaryText).toInt() + summary.compoundPaddingStart + summary.compoundPaddingEnd
        val actionText = ceil(Layout.getDesiredWidth(action.text, action.paint)).toInt()
        val actionWidth = maxOf(action.minimumWidth, action.minWidth, actionText + action.compoundPaddingStart + action.compoundPaddingEnd)
        return summaryWidth + actionWidth
    }
}
