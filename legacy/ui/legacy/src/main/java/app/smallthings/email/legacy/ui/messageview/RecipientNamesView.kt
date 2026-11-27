package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.util.AttributeSet
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isGone
import app.smallthings.email.legacy.ui.R
import android.widget.TextView

private const val MAX_NUMBER_OF_RECIPIENT_NAMES = 5

/**
 * View that displays the names of recipients of a message.
 *
 * Up to [MAX_NUMBER_OF_RECIPIENT_NAMES] names of recipients are displayed, followed by the number of recipients that
 * weren't displayed.
 *
 * Examples:
 * - to me, Alice, Bob, Charly +3
 * - to Camila Hyphenated-Nam… +5
 *
 * This custom layout uses [RecipientLayoutCreator] to figure out how many recipient names can be displayed without
 * being truncated. If not even one recipient name can be displayed without being truncated, we first measure the space
 * needed for number of additional recipients, then use the rest to display the first recipient and ellipsize the end.
 */
class RecipientNamesView(context: Context, attrs: AttributeSet?) : ViewGroup(context, attrs) {
    val maxNumberOfRecipientNames: Int = MAX_NUMBER_OF_RECIPIENT_NAMES

    private val recipientLayoutCreator: RecipientLayoutCreator

    private val recipientNameTextView: TextView
    private val recipientCountTextView: TextView
    private val additionRecipientSpacing: Int

    init {
        LayoutInflater.from(context).inflate(R.layout.recipient_names, this, true)
        recipientNameTextView = findViewById(R.id.recipient_names)
        recipientCountTextView = findViewById(R.id.recipient_count)
        additionRecipientSpacing = (recipientCountTextView.layoutParams as MarginLayoutParams).marginStart
    }

    private var recipientNames: List<CharSequence> = emptyList()
    private var numberOfRecipients: Int = 0
    private var measuredRecipientGap = 0

    private val textMeasure = object : TextMeasure {
        override fun measureRecipientNames(text: CharSequence): Int {
            return measureWidth(recipientNameTextView, text)
        }

        override fun measureRecipientCount(text: CharSequence): Int {
            return measureWidth(recipientCountTextView, text)
        }

        private fun measureWidth(textView: TextView, text: CharSequence): Int {
            if (textView.text != text) textView.text = text

            val widthMeasureSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            val heightMeasureSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            textView.measure(widthMeasureSpec, heightMeasureSpec)

            return textView.measuredWidth
        }
    }

    init {
        recipientLayoutCreator = RecipientLayoutCreator(
            textMeasure = textMeasure,
            maxNumberOfRecipientNames = MAX_NUMBER_OF_RECIPIENT_NAMES,
            recipientsFormat = context.getString(R.string.message_view_recipients_format),
            additionalRecipientSpacing = additionRecipientSpacing,
            additionalRecipientsPrefix = context.getString(R.string.message_view_additional_recipient_prefix),
        )

        if (isInEditMode) {
            recipientNames = listOf(
                "Grace Hopper",
                "Katherine Johnson",
                "Margaret Hamilton",
                "Adele Goldberg",
                "Steve Shirley",
            )
            numberOfRecipients = 8
        }
    }

    fun setTextSize(textSize: Int) {
        recipientNameTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSize.toFloat())
        recipientCountTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSize.toFloat())
    }

    fun setRecipients(recipientNames: List<CharSequence>, numberOfRecipients: Int) {
        if (recipientNames != this.recipientNames || numberOfRecipients != this.numberOfRecipients) {
            this.recipientNames = recipientNames
            this.numberOfRecipients = numberOfRecipients
            if (numberOfRecipients == 0) {
                recipientNameTextView.text = ""
                recipientCountTextView.text = ""
                recipientCountTextView.isGone = true
            }
            requestLayout()
        }
    }

    // Keep the date placement stable when the recipient envelope or contact name arrives.
    internal fun preferredInlineWidth(): Float = recipientNameTextView.textSize * 8

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        require(MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            "Width of RecipientNamesView needs to be constrained"
        }

        val availableWidth = MeasureSpec.getSize(widthMeasureSpec)
        val childHeightSpec = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(heightMeasureSpec), MeasureSpec.AT_MOST)
        } else heightMeasureSpec
        var nameWidth = availableWidth
        measuredRecipientGap = 0
        if (numberOfRecipients > 0) {
            val data = recipientLayoutCreator.createRecipientLayout(recipientNames, numberOfRecipients, availableWidth)
            if (recipientNameTextView.text != data.recipientList) recipientNameTextView.text = data.recipientList
            val count = data.additionalRecipients
            recipientCountTextView.isGone = count == null
            if (count != null) {
                if (recipientCountTextView.text != count) recipientCountTextView.text = count
                recipientCountTextView.measure(MeasureSpec.makeMeasureSpec(availableWidth, MeasureSpec.AT_MOST), childHeightSpec)
                val countWidth = recipientCountTextView.measuredWidth
                val remaining = (availableWidth - countWidth).coerceAtLeast(0)
                if (countWidth > 0) {
                    measuredRecipientGap = minOf(additionRecipientSpacing, (remaining - 1).coerceAtLeast(0))
                }
                nameWidth = remaining - measuredRecipientGap
            }
        }
        // Fallback glyphs can be taller than the empty label. Measure the final localized
        // text before publishing the row height to the header.
        recipientNameTextView.measure(MeasureSpec.makeMeasureSpec(nameWidth, MeasureSpec.AT_MOST), childHeightSpec)
        if (recipientNameTextView.measuredWidth == 0) measuredRecipientGap = 0
        val countHeight = if (numberOfRecipients > 0 && !recipientCountTextView.isGone) recipientCountTextView.measuredHeight else 0
        val height = maxOf(suggestedMinimumHeight, recipientNameTextView.measuredHeight, countHeight)
        setMeasuredDimension(availableWidth, resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (numberOfRecipients == 0) return
        val availableWidth = width
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val nameWidth = recipientNameTextView.measuredWidth
        val nameLeft = if (rtl) availableWidth - nameWidth else 0
        recipientNameTextView.layout(nameLeft, 0, nameLeft + nameWidth, recipientNameTextView.measuredHeight)
        if (recipientCountTextView.isGone) return

        val countWidth = recipientCountTextView.measuredWidth
        val countLeft = if (rtl) nameLeft - measuredRecipientGap - countWidth else nameLeft + nameWidth + measuredRecipientGap
        recipientCountTextView.layout(countLeft, 0, countLeft + countWidth, recipientCountTextView.measuredHeight)
    }

    override fun checkLayoutParams(p: LayoutParams?): Boolean {
        return p is MarginLayoutParams
    }

    override fun generateDefaultLayoutParams(): LayoutParams {
        return MarginLayoutParams(0, 0)
    }

    override fun generateLayoutParams(attrs: AttributeSet?): LayoutParams {
        return MarginLayoutParams(context, attrs)
    }
}
