package app.smallthings.email.legacy.ui.messageview

import android.text.SpannableStringBuilder
import android.text.TextUtils
import androidx.core.text.toSpanned
import org.smallthingz.ui.NativeReaderHeader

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
) : NativeReaderHeader() {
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

    override fun measureLabel(additionalCount: Boolean, count: Int): Int =
        if (additionalCount) textMeasure.measureRecipientCount("$additionalRecipientsPrefix$count")
        else textMeasure.measureRecipientNames(formattedNames(count))

    // Keep at most five localized, spanned candidates across width changes. Always remeasure
    // with the live TextViews so font, fallback glyph and configuration changes take effect.
    private fun formattedNames(count: Int): CharSequence =
        formatted[count - 1] ?: createRecipientList(names.subList(0, count)).also {
            if (it.length <= MAX_CACHED_LABEL_LENGTH) formatted[count - 1] = it
        }

    fun createRecipientLayout(totalNumberOfRecipients: Int, availableWidth: Int): RecipientLayoutData {
        require(names.isNotEmpty())
        val selection = selectRecipients(
            names.size, maxNumberOfRecipientNames, totalNumberOfRecipients, availableWidth, additionalRecipientSpacing,
        )
        val visible = (selection ushr 32).toInt()
        val additional = selection.toInt()
        return RecipientLayoutData(
            recipientList = formattedNames(visible),
            additionalRecipients = if (additional == 0) null else "$additionalRecipientsPrefix$additional",
        )
    }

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
