package app.smallthings.email.legacy.view

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.messageview.RecipientNamesView
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Place fullscreen recipient and date metadata on separate rows when the labels need more space. */
class NativeReaderParticipantsLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : ConstraintLayout(context, attrs, defStyleAttr) {
    private lateinit var sender: TextView
    private lateinit var crypto: View
    private lateinit var date: TextView
    private lateinit var recipients: RecipientNamesView
    private var fullscreen = false
    private var metadataOnOneLine: Boolean? = null
    private var inlineRecipientMinimumHeight = 0
    private var inlineAddressParams: LayoutParams? = null
    private var inlineDateParams: LayoutParams? = null
    private var inlineRecipientParams: LayoutParams? = null
    override fun onFinishInflate() {
        super.onFinishInflate()
        sender = findViewById(R.id.from)
        crypto = findViewById(R.id.crypto_status_icon)
        date = findViewById(R.id.date)
        recipients = findViewById(R.id.recipients)
    }

    fun setFullscreenMetadata(enabled: Boolean) {
        if (fullscreen == enabled) return
        fullscreen = enabled
        val address = findViewById<TextView>(R.id.reader_sender_address)
        if (enabled) {
            inlineAddressParams = LayoutParams(address.layoutParams as LayoutParams)
            address.layoutParams = LayoutParams(address.layoutParams as LayoutParams).apply {
                startToStart = PARENT_ID
                endToEnd = PARENT_ID
                topToBottom = LayoutParams.UNSET
                topToTop = PARENT_ID
                marginStart = dp(16)
                marginEnd = dp(16)
            }
        } else {
            inlineAddressParams?.let { address.layoutParams = it }
            inlineAddressParams = null
            recipients.minimumHeight = inlineRecipientMinimumHeight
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
            topToBottom = R.id.reader_sender_address
            topToTop = LayoutParams.UNSET
            bottomToBottom = LayoutParams.UNSET
            topMargin = 0
            bottomMargin = 0
            marginEnd = if (oneLine) dp(8) else dp(16)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (::date.isInitialized && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val contentWidth = MeasureSpec.getSize(widthMeasureSpec) - paddingStart - paddingEnd
            val measuredDate = if (date.visibility == GONE) 0 else {
                ceil(date.paint.measureText(date.text, 0, date.length())).toInt()
            }
            if (fullscreen) {
                bindFullscreenMetadata(
                    date.visibility != GONE && contentWidth >= measuredDate + preferredInlineMetadataWidth(),
                )
                val recipientHeight = maxOf(inlineRecipientMinimumHeight, sender.lineHeight)
                if (recipients.minimumHeight != recipientHeight) recipients.minimumHeight = recipientHeight
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun preferredInlineMetadataWidth(): Int {
        val leadingWidth = if (crypto.visibility == GONE) 0 else crypto.layoutParams.width + dp(4)
        val labelWidth = recipients.preferredInlineWidth()
        return maxOf(dp(160), dp(40) + leadingWidth + ceil(labelWidth).toInt())
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private companion object {
        const val PARENT_ID = ConstraintSet.PARENT_ID
    }
}
