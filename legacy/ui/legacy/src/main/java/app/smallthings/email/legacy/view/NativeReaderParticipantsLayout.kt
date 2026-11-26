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
    private lateinit var overflow: View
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
        overflow = findViewById(R.id.menu_overflow)
        val overflowWidth = overflow.layoutParams.width
        fixedInlineWidth = fromParams.marginStart + fromParams.marginEnd + overflowWidth
    }

    private fun preparePaneConstraints() {
        regular = ConstraintSet().apply { clone(this@NativeReaderParticipantsLayout) }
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
        if (::date.isInitialized && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val contentWidth = MeasureSpec.getSize(widthMeasureSpec) - paddingStart - paddingEnd
            val measuredDate = if (date.visibility == GONE) 0 else {
                ceil(date.paint.measureText(date.text, 0, date.length())).toInt()
            }
            val leadingWidth = if (avatar.visibility == GONE) 0 else avatarWidth
            val replyWidth = if (reply.visibility == GONE) 0 else reply.layoutParams.width
            val minMetadataWidth = maxOf(dp(96), measuredDate)
            val useCompact = overflow.visibility != GONE &&
                contentWidth < leadingWidth + fixedInlineWidth + replyWidth + minMetadataWidth
            if (isCompact != useCompact) {
                isCompact = useCompact
                if (!::regular.isInitialized) preparePaneConstraints()
                val constraints = if (useCompact) compact else regular
                // Only geometry belongs to the pane. Header binding owns live visibility, alpha and transforms.
                for (id in paneChildIds) {
                    val child = findViewById<View>(id)
                    val params = child.layoutParams as LayoutParams
                    constraints.applyToLayoutParams(id, params)
                    child.layoutParams = params
                }
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private companion object {
        val paneChildIds = intArrayOf(R.id.from, R.id.date, R.id.recipients, R.id.contact_picture, R.id.menu_overflow)
        const val END = ConstraintSet.END
        const val TOP = ConstraintSet.TOP
        const val BOTTOM = ConstraintSet.BOTTOM
        const val PARENT_ID = ConstraintSet.PARENT_ID
    }
}
