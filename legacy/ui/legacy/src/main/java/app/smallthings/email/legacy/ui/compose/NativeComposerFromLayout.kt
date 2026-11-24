package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import app.smallthings.email.legacy.ui.R
import kotlin.math.roundToInt

/** Keeps the sender picker wide while retaining the separate Reply-To and crypto targets. */
class NativeComposerFromLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    private lateinit var senderLane: View
    private lateinit var actions: View
    private lateinit var staticSender: View

    override fun onFinishInflate() {
        super.onFinishInflate()
        senderLane = getChildAt(0)
        actions = getChildAt(1)
        staticSender = senderLane.findViewById(R.id.identity)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val senderLayout = senderLane.layoutParams as LayoutParams
        val actionsLayout = actions.layoutParams as LayoutParams
        val hasPicker = staticSender.visibility == GONE
        val stacked = if (hasPicker && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            measureChildWithMargins(actions, widthMeasureSpec, 0, heightMeasureSpec, 0)
            val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
            val inlineSender = available - actions.measuredWidth - actionsLayout.leftMargin - actionsLayout.rightMargin
            inlineSender < (160f * resources.displayMetrics.density).roundToInt()
        } else {
            false
        }

        orientation = if (stacked) VERTICAL else HORIZONTAL
        senderLayout.width = if (stacked) LayoutParams.MATCH_PARENT else 0
        senderLayout.weight = if (stacked) 0f else 1f
        senderLayout.gravity = if (stacked) Gravity.START else Gravity.CENTER_VERTICAL
        actionsLayout.gravity = if (stacked) Gravity.END else Gravity.CENTER_VERTICAL
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
