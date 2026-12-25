package app.smallthings.email.legacy.view

import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import android.content.Context
import android.widget.FrameLayout
import android.view.MotionEvent
import androidx.core.view.OneShotPreDrawListener
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import kotlinx.coroutines.ensureActive

class NativeMessageBodyView @JvmOverloads constructor(context: Context, attrs: android.util.AttributeSet? = null) : FrameLayout(context, attrs) {
    fun interface RenderListener {
        fun onFinished(error: Throwable?)
    }
    fun interface LinkListener {
        fun onLinkClicked(url: String)
    }

    private var imageResolver: ReaderImageResolver? = null
    private var extendedJob: Job? = null
    private var extendedView: ExtendedMessageView? = null
    private var readableView: android.widget.TextView? = null
    private var extendedImagesAllowed = false
    private var links: LinkListener? = null
    private var editorRequest: (() -> Unit)? = null
    private var editorActive = false
    private var configured: WebViewConfig? = null
    private var readerProjection: NativeReaderProjection? = null
    internal var selectedProjectionOwner: ReaderHtmlCache.ProjectionOwner? = null

    internal fun rememberSelectedProjection() {
        selectedProjectionOwner?.let { readerProjection?.rememberSelected(it) }
    }

    internal fun forgetSelectedProjection() {
        selectedProjectionOwner?.let { ReaderHtmlCache.shared.forgetSelectedProjection(it) }
        selectedProjectionOwner = null
    }
    private var originalColors = false
    internal var nextSelectedProjectionTrace: ReaderOpenQaTrace.Trace? = null

    private fun projectionFor(html: String): NativeReaderProjection {
        val colors = context.nativeReaderPalette()
        val dark = configured?.useDarkMode ?: context.nativeThemeIsDark()
        val reusable = readerProjection
        val trace = nextSelectedProjectionTrace
        nextSelectedProjectionTrace = null
        if (reusable != null && reusable.source === html && reusable.colors == colors && reusable.dark == dark && reusable.originalColors == originalColors) {
            trace?.mark("selected-renderer-projection-hit")
            return reusable
        }
        trace?.mark("selected-renderer-projection-miss")
        return NativeReaderProjection.capture(context, html, colors, dark, originalColors).also {
            it.selectedOwner = selectedProjectionOwner
            readerProjection = it
        }
    }

    internal fun seedPressedProjection(projection: NativeReaderProjection) { readerProjection = projection }

    internal fun retireForSelected() {
        val projection = readerProjection
        retire()
        readerProjection = projection
    }

    internal var extendedTarget: ((String?, String?, String?) -> Boolean)? = null

    fun setLinkListener(listener: LinkListener?) {
        links = listener
    }

    fun showPictures() {
        extendedImagesAllowed = true
        extendedView?.showRemotePictures()
    }

    internal fun displayExtended(
        html: String,
        config: WebViewConfig,
        attachments: AttachmentResolver?,
        cacheKey: () -> String?,
        allowRemoteImages: Boolean,
        mayMount: () -> Boolean,
        onDeferred: () -> Unit,
        onLostAfterCommit: (() -> Unit)? = null,
        boundedTable: Boolean = false,
        onComplete: RenderListener,
    ) {
        cancelExtended()
        extendedImagesAllowed = allowRemoteImages
        val resolver = ReaderImageResolver(context, cacheKey).also { it.activate() }
        imageResolver = resolver
        val selected = if (editorRequest == null) projectionFor(html) else null
        val colors = selected?.colors ?: context.nativeReaderPalette()
        val dark = config.useDarkMode
        val packageName = context.packageName
        val ticket = previewTicket
        extendedJob = CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                // Ordinary correspondence needs only a selectable TextView. Skip
                // theme rewriting and WebView startup when all blocks fit.
                if (selected != null && !selected.originalColors && html.length <= 64 * 1024) {
                    val text = withContext(Dispatchers.Default) {
                        ReadableMessage.formatted(html, MessageHtmlThemeSlot.isGeneratedReaderDocument(html), { ensureActive() }) { url ->
                            if (ticket == previewTicket && imageResolver === resolver && mayMount()) links?.onLinkClicked(url)
                        }
                    }
                    if (ticket != previewTicket || imageResolver !== resolver) return@launch
                    if (!mayMount()) {
                        onDeferred()
                        return@launch
                    }
                    if (text != null) {
                        mountText(text, config, passive = false)
                        onComplete.onFinished(null)
                        return@launch
                    }
                }
                val document = withContext(Dispatchers.Default) {
                    val themed = selected?.layoutSource() ?: MessageHtmlThemeSlot.project(
                        html, NativeMessageHtmlTheme.css(colors, "--${packageName.replace('.', '-')}__blockquote-default-border-color"),
                    )
                    val defaults = if (themed === html) NativeMessageHtmlTheme.readerCanvas(colors, dark) else ""
                    ExtendedMessageDocument.prepare(themed, defaults, blockedReader = selected != null && !allowRemoteImages) {
                        ensureActive()
                    }
                }
                if (ticket != previewTicket || imageResolver !== resolver) return@launch
                if (!mayMount()) {
                    onDeferred()
                    return@launch
                }
                val view = ExtendedMessageView(context, document, config, attachments, resolver,
                    extendedImagesAllowed, { links?.onLinkClicked(it) }, { picturesBlocked?.invoke() }, extendedTarget) { error ->
                    if (ticket == previewTicket && imageResolver === resolver) onComplete.onFinished(error)
                }
                view.onLostAfterCommit = onLostAfterCommit?.let { lost ->
                    { if (ticket == previewTicket && imageResolver === resolver) lost() }
                }
                extendedView = view
                val content = if (boundedTable) ExtendedTableViewport(context, view) else view
                addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                view.loadDocument()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (ticket == previewTicket && imageResolver === resolver) onComplete.onFinished(failure)
            }
        }
    }

    internal fun displayReadable(
        html: String,
        config: WebViewConfig,
        mayMount: () -> Boolean,
        onDeferred: () -> Unit,
        onFailure: (Throwable) -> Unit = {},
        onReady: () -> Unit,
    ) {
        cancelExtended()
        val ticket = previewTicket
        extendedJob = CoroutineScope(Dispatchers.Main.immediate).launch {
            val passive = hasPreview
            val preview = if (passive) readerProjection?.takeIf { it.source === html } else null
            val content = try {
                withContext(Dispatchers.Default) {
                    if (passive) preview?.passiveText ?: ReadableMessage.preview(html) else ReadableMessage.prepare(html, { ensureActive() }) { url ->
                        if (previewTicket == ticket && mayMount()) links?.onLinkClicked(url)
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (ticket == previewTicket) {
                    if (mayMount()) onFailure(failure) else onDeferred()
                }
                return@launch
            }
            if (ticket != previewTicket) return@launch
            if (!mayMount()) {
                onDeferred()
                return@launch
            }
            mountText(content, config, passive)
            onReady()
        }
    }

    private fun mountText(content: CharSequence, config: WebViewConfig, passive: Boolean) {
        val colors = context.nativeReaderPalette()
        val gutter = (16 * resources.displayMetrics.density + 0.5f).toInt()
        val label = android.widget.TextView(context).apply {
            setPaddingRelative(gutter, 0, gutter, 0)
            setTextColor(colors.onSurface)
            setLinkTextColor(colors.primary)
            textSize = 16f * config.textZoom / 100f
            setTextIsSelectable(!passive)
            if (passive) importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            if (!passive && content is android.text.Spanned &&
                content.getSpans(0, content.length, ReadableMessage.Link::class.java).isNotEmpty()
            ) {
                movementMethod = android.text.method.LinkMovementMethod.getInstance()
                setOnLongClickListener {
                    val start = selectionStart
                    val end = selectionEnd
                    if (start < 0 || end <= start || readableView !== this) return@setOnLongClickListener false
                    val span = content.getSpans(start, end, ReadableMessage.Link::class.java).singleOrNull()
                        ?: return@setOnLongClickListener false
                    if (content.getSpanStart(span) != start || content.getSpanEnd(span) != end) return@setOnLongClickListener false
                    extendedTarget?.invoke(span.address, content.subSequence(start, end).toString(), null) == true
                }
            }
            setText(content.ifBlank { context.getString(app.smallthings.email.android.R.string.reader_no_readable_text) },
                if (passive) android.widget.TextView.BufferType.NORMAL else android.widget.TextView.BufferType.SPANNABLE)
        }
        readableView = label
        addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    internal fun cancelExtended() {
        extendedJob?.cancel()
        extendedJob = null
        imageResolver?.retire()
        imageResolver = null
        extendedView?.retireDocument()
        extendedView = null
        readableView?.let(::removeView)
        readableView = null
    }

    var picturesBlocked: (() -> Unit)? = null


    private var previewTicket = 0L
    internal var hasPreview = false
        private set
    internal var committedPreview: Long? = null
        private set

    fun configure(config: WebViewConfig) = configure(config, false)

    fun configure(config: WebViewConfig, originalColors: Boolean) {
        configured = config
        this.originalColors = originalColors
    }

    fun displayPreview(html: String, ready: () -> Unit) =
        displayPreparedPreview(html, null, ready)

    internal fun displayPreparedPreview(html: String, prepared: NativeReaderProjection?,
        ready: () -> Unit,
    ) {
        val ticket = previewTicket + 1
        retire()
        if (ticket != previewTicket) return
        readerProjection = prepared
        hasPreview = true
        setOnTouchListener { _, _ -> true }
        val projection = projectionFor(html)
        if (projection === prepared) ReaderOpenQaTrace.markContext("swipe-projection-hit")
        // A synchronous observer may have returned this renderer to another owner.
        if (ticket != previewTicket) return
        // Only a selected message may create a WebView or resolve pictures.
        renderPreview(html) {
            if (ticket == previewTicket && hasPreview) {
                committedPreview = ticket
                ready()
            }
        }
    }

    private fun renderPreview(html: String, ready: () -> Unit) {
        val ticket = previewTicket
        val config = configured ?: WebViewConfig(context.nativeThemeIsDark(), true, 100)
        displayReadable(html, config, { ticket == previewTicket && hasPreview }, {}, onReady = ready)
    }

    fun afterPreviewLayout(action: () -> Unit) {
        val ticket = previewTicket
        OneShotPreDrawListener.add(this) { if (ticket == previewTicket && hasPreview) action() }
        invalidate()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean =
        hasPreview || super.onInterceptTouchEvent(event)

    fun displayQuote(html: String, attachments: AttachmentResolver?) =
        displayEditor(html, attachments, allowRemote = false)

    fun displaySignature(html: String) = displayEditor(html, null, allowRemote = true)

    private fun displayEditor(html: String, attachments: AttachmentResolver?, allowRemote: Boolean) {
        retire()
        editorRequest = {
            editorActive = true
            val config = configured ?: WebViewConfig(context.nativeThemeIsDark(), true, 100)
            val ticket = previewTicket
            fun defer() {
                editorActive = false
                cancelExtended()
            }
            fun readable() {
                if (ticket == previewTicket && editorVisible()) {
                    displayReadable(html, config, ::editorVisible, ::defer) {}
                }
            }
            displayExtended(html, config, attachments, { null }, allowRemote, ::editorVisible, ::defer, ::readable) {
                if (it != null) readable()
            }
        }
        reconcileEditor()
    }

    private fun editorVisible() = isAttachedToWindow && isShown && windowVisibility == VISIBLE

    private fun reconcileEditor() {
        val request = editorRequest ?: return
        if (editorVisible()) {
            if (!editorActive) request()
        } else if (editorActive) {
            editorActive = false
            cancelExtended()
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        reconcileEditor()
    }

    override fun onDetachedFromWindow() {
        if (editorActive) {
            editorActive = false
            cancelExtended()
        }
        super.onDetachedFromWindow()
    }

    fun retire() {
        nextSelectedProjectionTrace = null
        readerProjection = null
        selectedProjectionOwner = null
        editorRequest = null
        editorActive = false
        previewTicket++
        cancelExtended()
        extendedImagesAllowed = false
        hasPreview = false
        committedPreview = null
        setOnTouchListener(null)
        picturesBlocked = null
    }
}
