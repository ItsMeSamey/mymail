package app.smallthings.email.legacy.ui.compose

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.core.os.BundleCompat
import app.smallthings.email.android.R as NativeThemeR
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_QUOTED_TEXT_SHOWN
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_QUOTE_PREFIX
import app.smallthings.email.core.android.account.AccountDefaultsProvider.Companion.DEFAULT_STRIP_SIGNATURE
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.QuoteStyle
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeTextStateColors
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.mcp.ui.WindowTextInspection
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
import kotlin.math.roundToInt
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeWindowBackdrop

/** Paint only. The existing editor keeps its buffer, spans, cursor, listeners and IME contract. */
internal fun EditText.bindNativeComposerPalette(palette: NativeSemanticPalette) {
    setTextColor(nativeTextStateColors(palette.onSurface, palette.pageDisabledContent))
    setHintTextColor(ColorStateList.valueOf(palette.onSurfaceVariant))
    setLinkTextColor(nativeTextStateColors(palette.primary, palette.pageDisabledContent))
    highlightColor = palette.pageSelection

    // Same public chrome API used by pinned NativeControls.tintEditorChrome. API 28 keeps its
    // construction-theme cursor/handles, whose host colorAccent is mapped to native primary.
    if (Build.VERSION.SDK_INT >= 29) {
        textCursorDrawable?.mutate()?.let { it.setTint(palette.primary); textCursorDrawable = it }
        textSelectHandle?.mutate()?.let { it.setTint(palette.primary); setTextSelectHandle(it) }
        textSelectHandleLeft?.mutate()?.let { it.setTint(palette.primary); setTextSelectHandleLeft(it) }
        textSelectHandleRight?.mutate()?.let { it.setTint(palette.primary); setTextSelectHandleRight(it) }
    }
}

/** Indeterminate operation owned by the existing fragment and its cancellation listener. */
internal class ComposerProgressSheet(
    private val activity: Activity,
    title: String?,
    message: String?,
    private val canCancel: () -> Boolean,
    onCancel: (Dialog) -> Unit,
) : AutoCloseable {
    private val indicator = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
        isIndeterminate = true
    }
    private val text = MailParagraph(activity, MailParagraphRole.BODY_MEDIUM,
        activity.nativeSemanticPalette().onSurfaceVariant).apply {
        setPlainText(message.orEmpty())
        isScreenReaderFocusable = true
    }
    private val body = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(indicator, LinearLayout.LayoutParams(-1, -2))
        addView(text, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = (12f * resources.displayMetrics.density).roundToInt()
        })
    }
    private val cancel = MaterialActionButton(activity, MaterialActionButton.Role.NEUTRAL_TEXT, ::requestCancel)
    private val footer = FrameLayout(activity).apply {
        addView(cancel, FrameLayout.LayoutParams(-2, -2, Gravity.END))
    }
    private val owner = PortableDialogWindow(
        activity, activity.window, title.orEmpty(), "", "", null, androidx.appcompat.R.attr.isLightTheme,
        takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
        contentSlots = SheetContentSlots(body, footer, ::refreshAppearance),
    ) { onCancel(dialog) }
    val dialog: Dialog get() = owner.dialog
    private val inspection = WindowTextInspection(requireNotNull(dialog.window).decorView) { dialog.isShowing }

    init {
        owner.setDismissalAdmission(canCancel)
        inspection.bind(text)
        refreshAppearance()
    }

    private fun requestCancel() {
        if (canCancel() && owner.acceptsContentAction()) owner.requestDismissal()
    }

    private fun refreshAppearance() {
        val palette = activity.nativeSemanticPalette()
        text.animateTextColor(palette.onSurfaceVariant)
        indicator.indeterminateTintList = ColorStateList.valueOf(palette.primary)
        bindCancel()
    }

    private fun bindCancel() {
        val allowed = canCancel()
        cancel.bind(activity.getString(android.R.string.cancel), allowed, activity.nativeThemeIsDark())
        cancel.visibility = if (allowed) View.VISIBLE else View.GONE
        if (!allowed) cancel.cancelInput()
    }

    fun refreshCancellation() {
        owner.refreshDismissalAdmission()
        bindCancel()
    }

    fun rebindEnvironment() = owner.rebindEnvironment()
    fun setOwnerResumed(resumed: Boolean) {
        if (!resumed) cancel.cancelInput()
        owner.setOwnerResumed(resumed)
    }

    override fun close() {
        inspection.close()
        cancel.close()
        owner.close()
    }
}

/** Shared paint cache for retained rows and off-hierarchy token snapshots; never owns editor state. */
internal class RecipientChromePalette(private val context: Context) {
    var dark = context.nativeThemeIsDark()
        private set
    private val surfaceValue = TypedValue()
    private var configuration = context.resources.configuration.hashCode()
    private var themeSurface = currentSurface()
    var colors = context.nativeSemanticPalette(dark)
        private set
    var accent: Int = matchInk()
        private set

    private fun matchInk(): Int {
        val grain = NativeSurfaceMaterial.foregroundGrainAlpha(dark)
        fun resolve(fill: Int, ink: Int) = NativeSurfaceMaterial.pageInk(fill, grain, ink).toInt()
        val ink = resolve(colors.surfaceContainerHighest, colors.primary)
        if (resolve(colors.surfaceContainerHigh, ink) == ink) return ink
        return resolve(colors.surfaceContainerHighest, colors.onSurface)
    }

    // A popup may open after a theme change. Each window needs its own mutable drawable.
    fun popupBackground(): Drawable {
        refresh()
        return surface(colors.surfaceContainerHigh, colors.outlineVariant, 12, 4)
    }

    fun surface(fill: Int, stroke: Int, radiusDp: Int, paddingDp: Int = 0): Drawable {
        val density = context.resources.displayMetrics.density
        val radius = radiusDp * density
        val clipped = object : DrawableWrapper(NativeWindowBackdrop.foreground(fill, dark)) {
            private val path = Path()
            override fun onBoundsChange(bounds: Rect) {
                super.onBoundsChange(bounds)
                path.rewind()
                path.addRoundRect(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(),
                    bounds.bottom.toFloat(), radius, radius, Path.Direction.CW)
            }
            override fun draw(canvas: Canvas) {
                val save = canvas.save()
                try {
                    canvas.clipPath(path)
                    super.draw(canvas)
                } finally {
                    canvas.restoreToCount(save)
                }
            }
        }
        val edge = GradientDrawable().apply {
            setColor(android.graphics.Color.TRANSPARENT)
            cornerRadius = radius
            setStroke(density.roundToInt().coerceAtLeast(1), stroke)
        }
        val padding = (paddingDp * density).roundToInt()
        return LayerDrawable(arrayOf(clipped, edge)).apply { setPadding(padding, padding, padding, padding) }
    }

    private fun currentSurface(): Int {
        val resolved = context.theme.resolveAttribute(NativeThemeR.attr.colorSurface, surfaceValue, true)
        return if (resolved &&
            surfaceValue.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT) {
            surfaceValue.data
        } else NativeSurfaceMaterial.pageColor(context, context.nativeThemeIsDark())
    }

    /** A token does not receive hierarchy configuration callbacks; sample only paint identity at draw time. */
    fun refresh(): Boolean {
        val currentConfiguration = context.resources.configuration.hashCode()
        val currentSurface = currentSurface()
        if (configuration == currentConfiguration && themeSurface == currentSurface) return false
        configuration = currentConfiguration
        themeSurface = currentSurface
        dark = context.nativeThemeIsDark()
        colors = context.nativeSemanticPalette(dark)
        accent = matchInk()
        return true
    }
}

/** Matching boundaries remain owned by RecipientAdapter; only the match ink follows the native palette. */
internal class NativeRecipientHighlightSpan(private val chrome: RecipientChromePalette) : CharacterStyle(), UpdateAppearance {
    override fun updateDrawState(textPaint: TextPaint) {
        textPaint.color = chrome.accent
    }
}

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
