package app.smallthings.email.legacy.view

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import app.smallthings.email.legacy.ui.R
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Keep the inline actions at ordinary widths and give metadata a full row in narrow panes. */
class NativeReaderParticipantsLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : ConstraintLayout(context, attrs, defStyleAttr) {
    private lateinit var regular: ConstraintSet
    private lateinit var compact: ConstraintSet
    private lateinit var date: TextView
    private lateinit var avatar: View
    private lateinit var reply: View
    private var avatarWidth = 0
    private var fixedInlineWidth = 0
    private var isCompact = false

    override fun onFinishInflate() {
        super.onFinishInflate()
        date = findViewById(R.id.date)
        avatar = findViewById(R.id.contact_picture)
        reply = findViewById(R.id.menu_primary_action)
        val avatarParams = avatar.layoutParams as LayoutParams
        avatarWidth = avatarParams.width + avatarParams.marginStart
        val fromParams = findViewById<View>(R.id.from).layoutParams as LayoutParams
        val overflowWidth = findViewById<View>(R.id.menu_overflow).layoutParams.width
        fixedInlineWidth = fromParams.marginStart + fromParams.marginEnd + overflowWidth
        regular = ConstraintSet().apply {
            clone(this@NativeReaderParticipantsLayout)
            for (index in 0 until childCount) {
                setVisibilityMode(getChildAt(index).id, ConstraintSet.VISIBILITY_MODE_IGNORE)
            }
        }
        compact = ConstraintSet().apply {
            clone(regular)
            for (id in intArrayOf(R.id.from, R.id.date, R.id.recipients)) {
                clear(id, END)
                connect(id, END, PARENT_ID, END, dp(16))
            }
            clear(R.id.contact_picture, BOTTOM)
            clear(R.id.recipients, BOTTOM)
            clear(R.id.menu_overflow, TOP)
            connect(R.id.menu_overflow, TOP, R.id.recipients, BOTTOM, dp(4))
            setMargin(R.id.menu_overflow, BOTTOM, dp(8))
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (::regular.isInitialized && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val contentWidth = MeasureSpec.getSize(widthMeasureSpec) - paddingStart - paddingEnd
            val measuredDate = if (date.visibility == GONE) 0 else {
                ceil(date.paint.measureText(date.text, 0, date.length())).toInt()
            }
            val leadingWidth = if (avatar.visibility == GONE) 0 else avatarWidth
            val replyWidth = if (reply.visibility == GONE) 0 else reply.layoutParams.width
            val minMetadataWidth = maxOf(dp(96), measuredDate)
            val useCompact = contentWidth < leadingWidth + fixedInlineWidth + replyWidth + minMetadataWidth
            if (isCompact != useCompact) {
                isCompact = useCompact
                (if (useCompact) compact else regular).applyTo(this)
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private companion object {
        const val END = ConstraintSet.END
        const val TOP = ConstraintSet.TOP
        const val BOTTOM = ConstraintSet.BOTTOM
        const val PARENT_ID = ConstraintSet.PARENT_ID
    }
}
