package app.smallthings.email.legacy.view

import android.content.Context
import android.util.AttributeSet
import android.widget.LinearLayout
import kotlin.math.roundToInt

/** Shares a metadata line with the receiving account while preserving room for the message details. */
class NativeReaderMetadataLayout(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val badge = getChildAt(1) as? NativeReaderAccountBadge
        val constrained = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED
        // In a very narrow split pane, the avatar, sender and recipients need the full width.
        val stack = badge?.visibility == VISIBLE && constrained && width < (248 * resources.displayMetrics.density).roundToInt()
        val direction = if (stack) VERTICAL else HORIZONTAL
        if (orientation != direction) {
            orientation = direction
            (getChildAt(0).layoutParams as LayoutParams).apply {
                this.width = if (stack) LayoutParams.MATCH_PARENT else 0
                weight = if (stack) 0f else 1f
            }
        }
        if (badge != null && badge.visibility == VISIBLE && constrained) {
            val params = badge.layoutParams as LayoutParams
            val available = (width - params.marginStart - params.marginEnd).coerceAtLeast(0)
            val limit = if (stack) available else available / 3
            if (badge.maxWidth != limit) badge.maxWidth = limit
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
