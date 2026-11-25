package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.print.PrintAttributes
import android.print.PrintManager
import android.text.TextUtils
import android.text.format.DateFormat
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.view.MessageWebView

class MessagePrinter(
    private val context: Context,
    private val appName: String,
    private val noSubjectText: String,
) {
    fun print(messageViewInfo: MessageViewInfo, allowRemoteImages: Boolean) {
        val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return

        val subject = messageViewInfo.message.subject ?: noSubjectText
        val headerHtml = buildHeaderHtml(messageViewInfo.message)
        val cleanBodyHtml = (messageViewInfo.text ?: "")
            .replace(Regex("(?i)<a\\b[^>]*>"), "")
            .replace(Regex("(?i)</a>"), "")
        val fullHtml = buildFullHtml(headerHtml, cleanBodyHtml, allowRemoteImages)

        val printWebView = MessageWebView(context)
        printWebView.blockNetworkData(!allowRemoteImages)
        printWebView.displayHtmlContentWithInlineAttachments(
            htmlText = fullHtml,
            attachmentResolver = null,
            onPageFinishedListener = {
                val jobName = "$appName: $subject"
                val printAdapter = printWebView.createPrintDocumentAdapter(jobName)
                printManager.print(jobName, printAdapter, PrintAttributes.Builder().build())
            },
        )
    }

    internal fun buildFullHtml(headerHtml: String, bodyHtml: String, allowRemoteImages: Boolean): String {
        // Enforce local-only image display even when a remote resource is in the WebView cache.
        val imagePolicy = if (allowRemoteImages) "" else
            "<meta http-equiv=\"Content-Security-Policy\" content=\"img-src cid: data:\">"
        return """
            <html>
            <head>
                $imagePolicy
                <style>
                    @page {
                        margin: 24px;
                    }
                    .page-wrapper {
                        padding: 24px;
                        font-family: Arial, sans-serif;
                        color: #000;
                    }
                    .page-wrapper > div p {
                        margin: 4px 0;
                    }
                </style>
            </head>
            <body>
                <div class="page-wrapper">
                    $headerHtml
                    $bodyHtml
                </div>
            </body>
            </html>
        """.trimIndent()
    }

    internal fun buildHeaderHtml(message: Message): String {

        val subject = TextUtils.htmlEncode(message.subject ?: noSubjectText)

        val from = message.from
            ?.joinToString(", ") { it.toDisplayString() }
            ?: ""

        val to = message.getRecipients(Message.RecipientType.TO)
            ?.joinToString(", ") { it.toDisplayString() }
            ?: ""

        val date = message.sentDate?.let { sentDate ->
            val dateFormat = DateFormat.getDateFormat(context)
            val timeFormat = DateFormat.getTimeFormat(context)

            "${dateFormat.format(sentDate)}, ${timeFormat.format(sentDate)}"
        } ?: ""

        return """
            <div style="font-size:15px; margin-bottom:16px;">
                <p><b>Subject:</b> $subject</p>
                <p><b>From:</b> $from</p>
                <p><b>Date:</b> $date</p>
                <p><b>To:</b> $to</p>
            </div>
            <hr style="border:none; border-top:1px solid #ccc; margin:12px 0;">
        """.trimIndent()
    }

    private fun Address.toDisplayString(): String {
        val name = personal ?: ""
        return if (name.isNotBlank() && address.isNotBlank()) {
            TextUtils.htmlEncode("$name <$address>")
        } else {
            TextUtils.htmlEncode(address.orEmpty())
        }
    }
}
