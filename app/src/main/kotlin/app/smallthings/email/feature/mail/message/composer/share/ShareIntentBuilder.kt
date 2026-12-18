package app.smallthings.email.legacy.ui.share

import android.content.Intent
import app.smallthings.email.backend.ComposerNavigation
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Message.RecipientType
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import app.smallthings.email.legacy.mail.internet.MimeUtility
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.message.extractors.TextPartFinder
import app.smallthings.email.legacy.message.html.HtmlConverter
import app.smallthings.email.legacy.message.quote.QuoteDateFormatter

/**
 * Create a Share intent containing important headers and the body text of a message
 */
class ShareIntentBuilder(
    private val resourceProvider: CoreResourceProvider,
    private val textPartFinder: TextPartFinder,
    private val quoteDateFormatter: QuoteDateFormatter,
) {
    // TODO: Pass MessageViewInfo and extract text from there
    // TODO: Use display HTML for EXTRA_HTML_TEXT and convert it to plain text for EXTRA_TEXT
    fun createShareIntent(message: LocalMessage, hideTimeZone: Boolean): Intent {
        val shareText = createShareText(message, hideTimeZone)

        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, shareText)
        }
    }

    private fun createShareText(message: LocalMessage, hideTimeZone: Boolean): String {
        val body = extractBodyText(message)
        val date = quoteDateFormatter.format(message.sentDate, hideTimeZone)
        val subject = message.subject
        val subjectLabel = if (subject != null) resourceProvider.messageHeaderSubject() else ""
        val dateLabel = if (date.isNotEmpty()) resourceProvider.messageHeaderDate() else ""
        val from = Address.toString(message.from)
        val fromLabel = if (from.isNotEmpty()) resourceProvider.messageHeaderFrom() else ""
        val to = Address.toString(message.getRecipients(RecipientType.TO))
        val toLabel = if (to.isNotEmpty()) resourceProvider.messageHeaderTo() else ""
        val cc = Address.toString(message.getRecipients(RecipientType.CC))
        val ccLabel = if (cc.isNotEmpty()) resourceProvider.messageHeaderCc() else ""
        return ComposerNavigation.shareHeaderV1(subject != null, subjectLabel, subject.orEmpty(),
            dateLabel, date, fromLabel, from, toLabel, to, ccLabel, cc) + body
    }

    private fun extractBodyText(message: LocalMessage): String {
        val part = textPartFinder.findFirstTextPart(message)
        if (part == null || part.body == null) return ""

        val text = MessageExtractor.getTextFromPart(part) ?: return ""
        return convertFromHtmlIfNecessary(part, text)
    }

    private fun convertFromHtmlIfNecessary(textPart: Part, text: String): String {
        return if (MimeUtility.isSameMimeType(textPart.mimeType, "text/html")) {
            HtmlConverter.htmlToText(text)
        } else {
            text
        }
    }
}
