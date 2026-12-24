package app.smallthings.email.legacy.ui.compose

import android.os.Bundle
import androidx.core.os.BundleCompat
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_QUOTED_TEXT_SHOWN
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_QUOTE_PREFIX
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_STRIP_SIGNATURE
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.QuoteStyle
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Multipart
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import app.smallthings.email.legacy.mail.internet.MimeUtility
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.message.IdentityField
import app.smallthings.email.legacy.message.IdentityHeaderParser
import app.smallthings.email.legacy.message.MessageBuilder
import app.smallthings.email.legacy.message.QuotedTextMode
import app.smallthings.email.legacy.message.SimpleMessageFormat
import app.smallthings.email.legacy.message.html.HtmlConverter
import app.smallthings.email.legacy.message.quote.ComposeQuote
import app.smallthings.email.legacy.message.quote.InsertableHtmlContent
import app.smallthings.email.legacy.message.signature.HtmlSignatureRemover
import app.smallthings.email.legacy.ui.compose.ComposerControls.Mode
import app.smallthings.email.legacy.ui.compose.MailComposerForm.QuoteMode

class QuotedMessagePresenter(
    private val messageCompose: MessageCompose,
    private val view: QuotedMessageMvpView,
    private var account: LegacyAccount,
) {
    private val textQuoteCreator = DI.get<ComposeQuote>()
    private var quoteState = 0
    private var quoteStyle = account.quoteStyle
    private var quotedHtmlContent: InsertableHtmlContent? = null
    private class GeneratedQuote(val source: MessageViewInfo, val action: Mode?, val text: String?)
    private var generated: GeneratedQuote? = null

    init {
        view.setOnClickPresenter(this)
    }

    private val quoteMode get() = modes[quoteState and 3]
    private val quoteFormat get() = formats[(quoteState ushr 2) and 3]
    val isForcePlainText get() = quoteState and 16 != 0
    fun includeQuotedText() = quoteMode == QuoteMode.SHOW

    private fun state(event: Int, value: Int) {
        quoteState = IdentityHeaderParser.quoteControlV1(quoteState, event, value)
    }

    private fun retireGeneratedQuote() {
        generated = null
        state(RETIRE, 0)
    }

    fun onSwitchAccount(account: LegacyAccount) {
        this.account = account
        refreshGeneratedQuote()
    }

    fun showOrHideQuotedText(mode: QuoteMode) {
        state(MODE, modes.indexOf(mode))
        publishVisibility()
    }

    private fun publishVisibility() {
        view.showOrHideQuotedText(quoteMode, quoteFormat)
    }

    @Throws(MessagingException::class)
    fun populateUIWithQuotedMessage(source: MessageViewInfo, show: Boolean, action: Mode?) {
        val hideZone = account.isHideTimeZone
        val plainOnly = isForcePlainText
        val strip = DEFAULT_STRIP_SIGNATURE && (action == Mode.REPLY || action == Mode.REPLY_ALL)
        val fields = textQuoteCreator.prepare(source.message, quoteStyle, hideZone)
        val html = if (plainOnly) null else {
            val content = editorText(source.rootPart, html = true)
            fields.html(if (strip) HtmlSignatureRemover.stripSignature(content) else content)
        }
        // Only a plain reply trims its signature. An HTML reply retains it in the text alternative.
        val content = editorText(source.rootPart, html = false)
        val plain = fields.plain(content, DEFAULT_QUOTE_PREFIX, plainOnly && strip)

        // Publish only once extraction of both alternatives has succeeded.
        state(FORMAT, if (plainOnly) 1 else 2)
        if (html != null) {
            quotedHtmlContent = html
            view.setQuotedHtml(html.quotedContent, source.attachmentResolver)
        }
        view.setQuotedText(plain)
        generated = GeneratedQuote(source, action, view.quotedText)
        state(GENERATED, (if (show) 2 else 1) or (if (hideZone) 4 else 0))
        publishVisibility()
    }

    private fun refreshGeneratedQuote(): Boolean {
        val current = generated ?: return true
        if (IdentityHeaderParser.quoteControlV1(quoteState, REFRESH_DATE, if (account.isHideTimeZone) 1 else 0) == 0) {
            return true
        }
        // Never replace a user's edits when switching account time-zone privacy settings.
        if (current.text != view.quotedText) {
            retireGeneratedQuote()
            return true
        }
        return try {
            populateUIWithQuotedMessage(current.source, includeQuotedText(), current.action)
            true
        } catch (_: MessagingException) {
            Log.e(TAG, "Unable to refresh the quoted date for the selected account")
            false
        }
    }

    fun builderSetProperties(builder: MessageBuilder): Boolean {
        if (!refreshGeneratedQuote()) return false
        builder.setQuoteStyle(quoteStyle)
            .setQuotedText(view.quotedText)
            .setQuotedTextMode(savedQuoteMode(quoteMode))
            .setQuotedHtmlContent(quotedHtmlContent)
        return true
    }

    fun onSaveInstanceState(outState: Bundle) {
        outState.putSerializable(STATE_KEY_QUOTED_TEXT_MODE, savedQuoteMode(quoteMode))
        outState.putSerializable(STATE_KEY_HTML_QUOTE, quotedHtmlContent)
        outState.putSerializable(STATE_KEY_QUOTED_TEXT_FORMAT, quoteFormat)
        outState.putBoolean(STATE_KEY_FORCE_PLAIN_TEXT, isForcePlainText)
    }

    fun onRestoreInstanceState(savedInstanceState: Bundle) {
        generated = null
        quotedHtmlContent = BundleCompat.getSerializable(savedInstanceState, STATE_KEY_HTML_QUOTE, InsertableHtmlContent::class.java)
        val format = BundleCompat.getSerializable(savedInstanceState, STATE_KEY_QUOTED_TEXT_FORMAT, SimpleMessageFormat::class.java)
        val mode = restoreQuoteMode(BundleCompat.getSerializable(
            savedInstanceState, STATE_KEY_QUOTED_TEXT_MODE, QuotedTextMode::class.java,
        ))
        val force = if (savedInstanceState.getBoolean(STATE_KEY_FORCE_PLAIN_TEXT)) 16 else 0
        state(RESTORE, modes.indexOf(mode) or (formats.indexOf(format) shl 2) or force)
        publishVisibility()
        // A restored activity has no source part. The preview already caches its inline images.
        quotedHtmlContent?.let { view.setQuotedHtml(it.quotedContent, null) }
    }

    @Throws(MessagingException::class)
    fun processMessageToForward(messageViewInfo: MessageViewInfo) {
        quoteStyle = QuoteStyle.HEADER
        populateUIWithQuotedMessage(messageViewInfo, true, Mode.FORWARD)
    }

    @Throws(MessagingException::class)
    fun initFromReplyToMessage(messageViewInfo: MessageViewInfo, action: Mode?) {
        populateUIWithQuotedMessage(messageViewInfo, DEFAULT_QUOTED_TEXT_SHOWN, action)
    }

    /** Stage the complete editor and quote before allowing the caller to bind the envelope. */
    @JvmOverloads
    @Throws(MessagingException::class)
    fun processDraftMessage(info: MessageViewInfo, fields: Map<IdentityField, String>, bindEnvelope: Runnable = Runnable {}) {
        val style = fields[IdentityField.QUOTE_STYLE]
        val format = fields[IdentityField.MESSAGE_FORMAT]
        val offset = fields[IdentityField.OFFSET]
        val length = fields[IdentityField.LENGTH]
        val plainOffset = fields[IdentityField.PLAIN_OFFSET]
        val plainLength = fields[IdentityField.PLAIN_LENGTH]
        val plan = IdentityHeaderParser.draftQuote(
            format, fields[IdentityField.QUOTED_TEXT_MODE], style,
            if (format == "AUTO") singleBody(info.rootPart) else null,
            offset != null, length != null, plainOffset != null && plainLength != null,
        )
        if (plan < 0) throw MessagingException("Ambiguous draft metadata")

        val mode = when {
            plan and IdentityHeaderParser.SHOW != 0 -> QuoteMode.SHOW
            plan and IdentityHeaderParser.HIDE != 0 -> QuoteMode.HIDE
            else -> QuoteMode.NONE
        }
        val resolvedStyle = style?.let { QuoteStyle.valueOf(it) } ?: account.quoteStyle
        val parts = arrayOfNulls<String>(3) // Editor, quote, optional plain quote.
        val anchors = IntArray(2)
        val body = IdentityHeaderParser.stageEditorV1(
            plan, resolvedStyle == QuoteStyle.PREFIX, offset, length, plainOffset, plainLength, parts, anchors,
            draftInput(info.rootPart, fields),
        )
        when (body) {
            -2 -> throw MessagingException("Unreadable draft body")
            -3 -> throw MessagingException("Invalid draft body range")
            -4 -> throw MessagingException("Invalid HTML draft footer")
            !in 0..3 -> throw MessagingException("Invalid draft staging receipt")
        }
        val rich = if (body == 3) InsertableHtmlContent(parts[1], anchors[0], anchors[1]) else null
        bindEnvelope.run()
        retireGeneratedQuote()
        quoteStyle = resolvedStyle
        when (body) {
            0 -> {
                view.setMessageContentCharacters(parts[0])
                state(FORCE_TEXT, 0)
                showOrHideQuotedText(mode)
                return
            }
            1 -> {
                state(FORMAT, 1)
                parts[1]?.let(view::setQuotedText)
                view.setMessageContentCharacters(parts[0])
            }
            else -> {
                state(FORMAT, 2)
                view.setMessageContentCharacters(parts[0])
                if (rich != null) {
                    quotedHtmlContent = rich
                    view.setQuotedHtml(rich.quotedContent, info.attachmentResolver)
                }
                parts[2]?.let(view::setQuotedText)
            }
        }
        val cursor = fields[IdentityField.CURSOR_POSITION]?.toIntOrNull() ?: 0
        try {
            view.setMessageContentCursorPosition(cursor)
        } catch (_: RuntimeException) {
            Log.e(TAG, "Ignoring a draft cursor outside the restored editor")
        }
        showOrHideQuotedText(mode)
    }

    fun onClickShowQuotedText() = changeVisibility(QuoteMode.SHOW)
    fun onClickDeleteQuotedText() = changeVisibility(QuoteMode.HIDE)

    private fun changeVisibility(mode: QuoteMode) {
        showOrHideQuotedText(mode)
        messageCompose.updateMessageFormat()
        messageCompose.saveDraftEventually()
    }

    fun onClickEditQuotedText() {
        state(FORCE_TEXT, 0)
        messageCompose.loadQuotedTextForEdit()
    }

    companion object {
        private const val TAG = "QuotedMessagePresenter"
        private const val STATE_KEY_HTML_QUOTE = "state:htmlQuote"
        private const val STATE_KEY_QUOTED_TEXT_MODE = "state:quotedTextShown"
        private const val STATE_KEY_QUOTED_TEXT_FORMAT = "state:quotedTextFormat"
        private const val STATE_KEY_FORCE_PLAIN_TEXT = "state:forcePlainText"

        // Rust's quote controller uses these explicit indices independently of UI enum order.
        private val modes = arrayOf(QuoteMode.NONE, QuoteMode.HIDE, QuoteMode.SHOW)
        private val formats = arrayOf(null, SimpleMessageFormat.TEXT, SimpleMessageFormat.HTML)
        private const val MODE = 1
        private const val FORMAT = 2
        private const val FORCE_TEXT = 3
        private const val RETIRE = 4
        private const val GENERATED = 5
        private const val REFRESH_DATE = 6
        private const val RESTORE = 7

        // Saved activities and draft headers retain their original wire type.
        @JvmStatic
        fun savedQuoteMode(mode: QuoteMode) = QuotedTextMode.valueOf(mode.name)

        @JvmStatic
        fun restoreQuoteMode(saved: QuotedTextMode?) = saved?.let { QuoteMode.valueOf(it.name) } ?: QuoteMode.NONE

        private fun draftInput(root: Part?, fields: Map<IdentityField, String>) = object : IdentityHeaderParser.DraftInput {
            @Throws(MessagingException::class)
            override fun readPart(kind: Int): String? {
                if (kind == 0) return editorText(root, html = false)
                val type = if (kind == 2) "text/html" else "text/plain"
                val part = root?.let { MimeUtility.findFirstPartByMimeType(it, type) }
                if (part == null && kind == 3) return null
                return part?.let { MessageExtractor.getTextFromPart(it) } ?: throw MessagingException("Unreadable draft body")
            }

            override fun footer(): Long {
                val raw = fields[IdentityField.FOOTER_OFFSET] ?: return 1L shl 32
                // Retain Java's Unicode digit and signed integer overflow behavior.
                return try {
                    Integer.parseInt(raw).toLong()
                } catch (_: NumberFormatException) {
                    2L shl 32
                }
            }
        }

        private fun editorText(root: Part?, html: Boolean): String {
            if (root == null) throw MessagingException("Unreadable draft body")
            val selected = MessageExtractor.preferredText(root, html) ?: return ""
            val text = MessageExtractor.getTextFromPart(selected).orEmpty()
            if (MimeUtility.isSameMimeType(selected.mimeType, "text/html") == html) return text
            return if (html) HtmlConverter.textToHtml(text) else HtmlConverter.htmlToText(text)
        }

        private fun singleBody(root: Part?): Array<String>? {
            val types = mutableListOf<String>()
            var current = root
            repeat(9) {
                val part = current ?: return null
                // Check raw headers at every depth, including malformed Content-ID values.
                if (part.getHeader("Content-ID").isNotEmpty() || part.getHeader("Content-Disposition").isNotEmpty()) {
                    return null
                }
                types.add(part.getHeader("Content-Type").singleOrNull() ?: return null)
                val body = part.body ?: return null
                if (body is Message) return null
                if (body !is Multipart) return types.toTypedArray()
                if (body.count != 1) return null
                current = body.getBodyPart(0)
            }
            return null
        }
    }
}
