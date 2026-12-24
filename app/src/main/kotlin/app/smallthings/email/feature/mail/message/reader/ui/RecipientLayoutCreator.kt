package app.smallthings.email.legacy.ui.messageview

import android.text.SpannableStringBuilder
import android.text.TextUtils
import androidx.core.text.toSpanned

private const val LIST_SEPARATOR = ", "
private const val MAX_CACHED_LABEL_LENGTH = 4096

/**
 * Calculates how many recipient names can be displayed given the available width.
 *
 * We display up to [maxNumberOfRecipientNames] recipient names, then the number of additional recipients.
 *
 * Example:
 *   to me, Alice, Bob, Charly, Dora +11
 *
 * If there's not enough room to display the first recipient name, we return it anyway and expect the component that is
 * actually rendering the text to ellipsize [RecipientLayoutData.recipientList], but not
 * [RecipientLayoutData.additionalRecipients].
 */
internal class RecipientLayoutCreator(
    private val textMeasure: TextMeasure,
    private val maxNumberOfRecipientNames: Int,
    recipientsFormat: String,
    private val additionalRecipientSpacing: Int,
    private val additionalRecipientsPrefix: String,
) {
    private var names: List<CharSequence> = emptyList()
    private val formatted = arrayOfNulls<CharSequence>(maxNumberOfRecipientNames.coerceAtLeast(1))
    private val recipientsPrefix: String
    private val recipientsSuffix: String

    init {
        require(recipientsFormat.contains("%s")) { "recipientFormat must contain '%s'" }
        recipientsPrefix = recipientsFormat.substringBefore("%s")
        recipientsSuffix = recipientsFormat.substringAfter("%s")
    }

    /** Drop the old envelope's spans immediately on a clear or contact rebind. */
    fun bindNames(values: List<CharSequence>): Boolean {
        if (names == values) return false
        names = values.map(TextUtils::stringOrSpannedString)
        formatted.fill(null)
        return true
    }

    // Keep at most five localized, spanned candidates across width changes. Always remeasure
    // with the live TextViews so font, fallback glyph and configuration changes take effect.
    private fun formattedNames(count: Int): CharSequence =
        formatted[count - 1] ?: createRecipientList(names.subList(0, count)).also {
            if (it.length <= MAX_CACHED_LABEL_LENGTH) formatted[count - 1] = it
        }

    fun createRecipientLayout(totalNumberOfRecipients: Int, availableWidth: Int): RecipientLayoutData {
        require(names.isNotEmpty())
        if (names.size == 1) return RecipientLayoutData(formattedNames(1), null)
        val total = totalNumberOfRecipients.coerceAtLeast(0)
        for (visible in minOf(names.size, maxNumberOfRecipientNames) downTo 2) {
            val label = formattedNames(visible)
            val width = textMeasure.measureRecipientNames(label)
            if (width > availableWidth) continue
            val badge = additionalLabel(total - visible)
            if (badge == null ||
                width.toLong() + additionalRecipientSpacing + textMeasure.measureRecipientCount(badge) <= availableWidth
            ) {
                return RecipientLayoutData(label, badge)
            }
        }
        return RecipientLayoutData(formattedNames(1), additionalLabel(total - 1))
    }

    private fun additionalLabel(count: Int): String? = if (count > 0) "$additionalRecipientsPrefix$count" else null

    private fun createRecipientList(recipientNames: List<CharSequence>): CharSequence {
        return recipientNames.joinTo(
            buffer = SpannableStringBuilder(),
            separator = LIST_SEPARATOR,
            prefix = recipientsPrefix,
            postfix = recipientsSuffix,
        ).toSpanned()
    }
}

internal data class RecipientLayoutData(
    val recipientList: CharSequence,
    val additionalRecipients: String?,
)

internal interface TextMeasure {
    /**
     * Measure the width of the supplied recipient names when rendered.
     */
    fun measureRecipientNames(text: CharSequence): Int

    /**
     * Measure the width of the supplied recipient count when rendered.
     */
    fun measureRecipientCount(text: CharSequence): Int
}
