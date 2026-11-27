package app.smallthings.email.legacy.view

import android.content.Context
import android.text.Layout
import android.util.AttributeSet
import android.view.View
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.messageview.RecipientNamesView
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
    private lateinit var sender: TextView
    private lateinit var crypto: View
    private lateinit var date: TextView
    private lateinit var avatar: View
    private lateinit var reply: View
    private lateinit var overflow: View
    private lateinit var recipients: RecipientNamesView
    private var fullscreen = false
    private var metadataOnOneLine: Boolean? = null
    private var inlineSenderParams: LayoutParams? = null
    private var inlineRecipientMinimumHeight = 0
    private var inlineDateParams: LayoutParams? = null
    private var inlineRecipientParams: LayoutParams? = null
    private var avatarWidth = 0
    private var fixedInlineWidth = 0
    private var isCompact = false

    override fun onFinishInflate() {
        super.onFinishInflate()
        sender = findViewById(R.id.from)
        crypto = findViewById(R.id.crypto_status_icon)
        date = findViewById(R.id.date)
        avatar = findViewById(R.id.contact_picture)
        recipients = findViewById(R.id.recipients)
        reply = findViewById(R.id.menu_primary_action)
        val avatarParams = avatar.layoutParams as LayoutParams
        avatarWidth = avatarParams.width + avatarParams.marginStart
        val fromParams = findViewById<View>(R.id.from).layoutParams as LayoutParams
        overflow = findViewById(R.id.menu_overflow)
        val overflowWidth = overflow.layoutParams.width
        fixedInlineWidth = fromParams.marginStart + fromParams.marginEnd + overflowWidth
    }

    fun setFullscreenMetadata(enabled: Boolean) {
        if (fullscreen == enabled) return
        fullscreen = enabled
        if (!enabled) {
            inlineSenderParams?.let { sender.layoutParams = it }
            inlineSenderParams = null
            recipients.minimumHeight = inlineRecipientMinimumHeight
            recipients.visibility = VISIBLE
            inlineDateParams?.let { date.layoutParams = it }
            inlineRecipientParams?.let { recipients.layoutParams = it }
            inlineDateParams = null
            inlineRecipientParams = null
            metadataOnOneLine = null
        }
        requestLayout()
    }

    private fun bindFullscreenMetadata(oneLine: Boolean) {
        if (metadataOnOneLine == oneLine) return
        if (inlineDateParams == null) {
            inlineSenderParams = LayoutParams(sender.layoutParams as LayoutParams)
            inlineRecipientMinimumHeight = recipients.minimumHeight
            inlineDateParams = LayoutParams(date.layoutParams as LayoutParams)
            inlineRecipientParams = LayoutParams(recipients.layoutParams as LayoutParams)
        }
        metadataOnOneLine = oneLine
        date.layoutParams = (date.layoutParams as LayoutParams).apply {
            width = if (oneLine) LayoutParams.WRAP_CONTENT else 0
            startToStart = if (oneLine) LayoutParams.UNSET else PARENT_ID
            endToStart = LayoutParams.UNSET
            endToEnd = PARENT_ID
            topToBottom = if (oneLine) LayoutParams.UNSET else R.id.recipients
            topToTop = if (oneLine) R.id.recipients else LayoutParams.UNSET
            marginStart = dp(16)
            marginEnd = dp(16)
            topMargin = 0
        }
        recipients.layoutParams = (recipients.layoutParams as LayoutParams).apply {
            endToStart = if (oneLine) R.id.date else LayoutParams.UNSET
            endToEnd = if (oneLine) LayoutParams.UNSET else PARENT_ID
            topToBottom = LayoutParams.UNSET
            topToTop = PARENT_ID
            bottomToBottom = LayoutParams.UNSET
            topMargin = 0
            bottomMargin = 0
            marginEnd = if (oneLine) dp(8) else dp(16)
        }
        // The unselected page shows its own sender in the same measured rectangle used for
        // recipients after the shared toolbar takes ownership of the sender heading.
        sender.layoutParams = (sender.layoutParams as LayoutParams).apply {
            startToEnd = LayoutParams.UNSET
            startToStart = R.id.recipients
            endToStart = LayoutParams.UNSET
            endToEnd = R.id.recipients
            topToTop = R.id.recipients
            bottomToBottom = R.id.recipients
            width = 0
            height = 0
            marginStart = 0
            marginEnd = 0
            topMargin = 0
        }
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
            val useCompact = !fullscreen && overflow.visibility != GONE &&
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
            if (fullscreen) {
                bindFullscreenMetadata(
                    date.visibility != GONE && contentWidth >= measuredDate + preferredInlineMetadataWidth(),
                )
                recipients.minimumHeight = maxOf(inlineRecipientMinimumHeight, sender.lineHeight)
                recipients.visibility = if (sender.visibility == VISIBLE) INVISIBLE else VISIBLE
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun preferredInlineMetadataWidth(): Int {
        val senderWidth = Layout.getDesiredWidth(sender.text, sender.paint).coerceAtMost(sender.textSize * 8)
        val leadingWidth = if (crypto.visibility == GONE) 0 else crypto.layoutParams.width + dp(4)
        val labelWidth = maxOf(senderWidth, recipients.preferredInlineWidth())
        return maxOf(dp(160), dp(40) + leadingWidth + ceil(labelWidth).toInt())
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
