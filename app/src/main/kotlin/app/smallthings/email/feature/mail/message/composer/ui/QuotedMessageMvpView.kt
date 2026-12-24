package app.smallthings.email.legacy.ui.compose

import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.legacy.FontSizes
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.helper.toCrLf
import app.smallthings.email.legacy.helper.toLf
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.message.SimpleMessageFormat
import app.smallthings.email.legacy.message.html.DisplayHtmlFactory
import app.smallthings.email.legacy.ui.compose.MailComposerForm.QuoteMode
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.WebViewConfigProvider

class QuotedMessageMvpView(messageCompose: MessageCompose) {
    private val displayHtmlFactory = DI.get<DisplayHtmlFactory>()
    private val webViewConfigProvider = DI.get<WebViewConfigProvider>()
    private val reveal = messageCompose.requireViewById<View>(R.id.quoted_text_show)
    private val group = messageCompose.requireViewById<View>(R.id.quoted_text_bar)
    private val edit = messageCompose.requireViewById<View>(R.id.quoted_text_edit)
    private val delete = messageCompose.requireViewById<View>(R.id.quoted_text_delete)
    private val editor = messageCompose.requireViewById<EditText>(R.id.quoted_text)
    private val preview = messageCompose.requireViewById<NativeMessageBodyView>(R.id.quoted_html)
    private val messageContent = messageCompose.requireViewById<EditText>(R.id.message_content)

    init {
        editor.getInputExtras(true)?.putBoolean("allowEmoji", true)
        if (DI.get<GeneralSettingsManager>().getConfig().privacy.isIncognitoKeyboardEnabled) {
            editor.imeOptions = editor.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
    }

    fun setOnClickPresenter(presenter: QuotedMessagePresenter) {
        reveal.setOnClickListener { presenter.onClickShowQuotedText() }
        edit.setOnClickListener { presenter.onClickEditQuotedText() }
        delete.setOnClickListener { presenter.onClickDeleteQuotedText() }
    }

    fun addTextChangedListener(watcher: TextWatcher) {
        editor.addTextChangedListener(watcher)
    }

    fun showOrHideQuotedText(mode: QuoteMode, quotedTextFormat: SimpleMessageFormat?) {
        MailComposerForm.bindQuote(mode, quotedTextFormat == SimpleMessageFormat.HTML, reveal, group, editor, preview, edit)
    }

    fun setFontSizes(fontSizes: FontSizes, fontSize: Int) {
        fontSizes.setViewTextSize(editor, fontSize)
    }

    fun setQuotedHtml(quotedContent: String, attachmentResolver: AttachmentResolver?) {
        val appearance = webViewConfigProvider.current()
        preview.configure(appearance)
        val html = displayHtmlFactory.create(HtmlSettings(appearance.useDarkMode)).wrapMessageContent(quotedContent)
        preview.displayQuote(html, attachmentResolver)
    }

    val quotedText: String get() = editor.text.toCrLf().orEmpty()

    fun setQuotedText(quotedText: String?) {
        editor.setText(quotedText.toLf())
    }

    fun setMessageContentCharacters(text: String?) {
        messageContent.setText(text.toLf())
    }

    fun setMessageContentCursorPosition(position: Int) {
        messageContent.setSelection(position)
    }
}
