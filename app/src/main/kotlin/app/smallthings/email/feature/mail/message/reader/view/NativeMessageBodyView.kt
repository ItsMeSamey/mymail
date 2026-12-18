package app.smallthings.email.legacy.view

import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import android.content.Context
import android.net.Uri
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
import org.smallthingz.blitz.PlainLayoutTransfer
import org.smallthingz.blitz.EmailHtmlView.LayoutWire
import org.smallthingz.blitz.MessageBodyView
import org.smallthingz.blitz.UnsupportedDocumentException

class NativeMessageBodyView @JvmOverloads constructor(context: Context, attrs: android.util.AttributeSet? = null) : MessageBodyView(context, attrs) {
    override fun hasExtendedTableFallback() = true
    internal var onWindowedNativeTableLost: ((UnsupportedDocumentException) -> Unit)? = null
    internal var nativeTableSelected: (() -> Boolean)? = null
    override fun useWindowedTables() = onWindowedNativeTableLost != null && nativeTableSelected?.invoke() == true
    override fun onWindowedTableLost(error: UnsupportedDocumentException) {
        onWindowedNativeTableLost?.invoke(error)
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

    // Native render rechecks this viewport from its own work request before using a restored wire.
    private data class PortableViewport(val width: Int, val height: Int, val density: Float, val scale: Float)
    @Volatile private var portableViewport: PortableViewport? = null
    private fun capturePortableViewport(w: Int) {
        val metrics = resources.displayMetrics
        portableViewport = if (w <= 0) null else PortableViewport(w,metrics.heightPixels,metrics.density,resources.configuration.fontScale)
    }

    override fun onSizeChanged(w: Int,h: Int,oldw: Int,oldh: Int) {
        capturePortableViewport(w)
        super.onSizeChanged(w,h,oldw,oldh)
    }

    private var selectedWireEpoch = -1L

    internal fun rememberSelectedProjection() {
        val owner = selectedProjectionOwner ?: return
        val projection = readerProjection ?: return
        projection.rememberSelected(owner, committingLayoutWire(projection.source), selectedWireEpoch, resources.configuration.fontScale)
    }

    internal fun discardPendingWire() = discardLayoutHandoff()

    internal fun forgetSelectedProjection() {
        discardPendingWire()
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

    private class PressedLayout(val projection: NativeReaderProjection, val config: WebViewConfig) {
        val transfer = PlainLayoutTransfer<Document>()
    }
    private var pressedLayout: PressedLayout? = null

    internal fun seedPressedProjection(projection: NativeReaderProjection) { readerProjection = projection }

    internal fun discardPressedLayout() { pressedLayout = null }

    internal fun retireForSelected() {
        val projection = readerProjection
        val pressed = pressedLayout
        retire()
        readerProjection = projection
        pressedLayout = pressed
    }
    internal var extendedTarget: ((String?, String?, String?) -> Boolean)? = null

    override fun setLinkListener(listener: LinkListener?) {
        links = listener
        super.setLinkListener(listener)
    }

    override fun showPictures() {
        extendedImagesAllowed = true
        extendedView?.showRemotePictures() ?: super.showPictures()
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
            } catch (failure: RuntimeException) {
                if (ticket == previewTicket && imageResolver === resolver) onComplete.onFinished(failure)
            }
        }
    }

    internal fun displayReadable(
        html: String,
        config: WebViewConfig,
        mayMount: () -> Boolean,
        onDeferred: () -> Unit,
        onReady: () -> Unit,
    ) {
        cancelExtended()
        val ticket = previewTicket
        extendedJob = CoroutineScope(Dispatchers.Main.immediate).launch {
            val content = try {
                withContext(Dispatchers.Default) {
                    ReadableMessage.prepare(html, { ensureActive() }) { url ->
                        if (previewTicket == ticket && mayMount()) links?.onLinkClicked(url)
                    }
                }
            } catch (_: java.io.UncheckedIOException) {
                // The HTML reader reports this if its input can't be consumed.
                ""
            }
            if (ticket != previewTicket) return@launch
            if (!mayMount()) {
                onDeferred()
                return@launch
            }
            val colors = context.nativeReaderPalette()
            val gutter = (16 * resources.displayMetrics.density + 0.5f).toInt()
            val label = android.widget.TextView(context).apply {
                setPaddingRelative(gutter, 0, gutter, 0)
                setTextColor(colors.onSurface)
                setLinkTextColor(colors.primary)
                textSize = 16f * config.textZoom / 100f
                setTextIsSelectable(true)
                if (content is android.text.Spanned &&
                    content.getSpans(0, content.length, android.text.style.ClickableSpan::class.java).isNotEmpty()
                ) movementMethod = android.text.method.LinkMovementMethod.getInstance()
                setText(content.ifBlank { context.getString(app.smallthings.email.android.R.string.reader_no_readable_text) },
                    android.widget.TextView.BufferType.SPANNABLE)
            }
            readableView = label
            addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            onReady()
        }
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
    override fun onRemotePicturesBlocked() { picturesBlocked?.invoke() }

    private var previewTicket = 0L
    internal var hasPreview = false
        private set
    internal var committedPreview: Long? = null
        private set

    fun configure(config: WebViewConfig) = configure(config, false)

    fun configure(config: WebViewConfig, originalColors: Boolean) {
        configured = config
        this.originalColors = originalColors
        setAutoFitWidth(config.autoFitWidth)
        configure(config.useDarkMode, config.textZoom)
    }

    fun displayPreview(html: String, pressedPlain: Boolean = false, ready: () -> Unit) =
        displayPreparedPreview(html, null, pressedPlain, ready)

    internal fun displayPreparedPreview(html: String, prepared: NativeReaderProjection?, pressedPlain: Boolean = false,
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
        val config = configured
        val pressed = if (pressedPlain && config != null && html.length <= 16384) PressedLayout(projection, config) else null
        pressedLayout = pressed
        displayPlainTransfer(html, true, null, null, { error ->
            if (ticket == previewTicket && error == null) {
                committedPreview = ticket
                ready()
            }
        }, projection::compactSource, pressed?.transfer, true)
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
        displayWithImages(html, attachments, { null }, allowRemote, null) { error ->
            if (error is UnsupportedDocumentException) {
                clearMessage()
                editorRequest = {
                    editorActive = true
                    val config = configured ?: WebViewConfig(context.nativeThemeIsDark(), true, 100)
                    displayExtended(html, config, attachments, { null }, allowRemote, ::editorVisible, {
                        editorActive = false
                        cancelExtended()
                    }) {}
                }
                reconcileEditor()
            }
        }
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

    internal fun display(
        html: String,
        attachments: AttachmentResolver?,
        cacheKey: () -> String?,
        allowRemoteImages: Boolean,
        onComplete: RenderListener,
    ) = displayWithImages(html, attachments, cacheKey, allowRemoteImages, projectionFor(html), onComplete)

    private fun displayWithImages(
        html: String,
        attachments: AttachmentResolver?,
        cacheKey: () -> String?,
        allowRemoteImages: Boolean,
        projection: NativeReaderProjection?,
        onComplete: RenderListener,
    ) {
        if (projection == null) onWindowedNativeTableLost = null
        editorRequest = null
        editorActive = false
        cancelExtended()
        extendedImagesAllowed = allowRemoteImages
        val resolver = ReaderImageResolver(context, cacheKey).also { it.activate() }
        imageResolver = resolver
        val pressed = pressedLayout?.takeIf { !allowRemoteImages && it.projection === projection && it.config == configured }
        pressedLayout = null
        val owner = selectedProjectionOwner
        val layoutSource: SourceProjection? = if (projection != null && owner != null && !allowRemoteImages) {
            val epoch = ReaderHtmlCache.shared.currentWireEpoch()
            selectedWireEpoch = epoch
            capturePortableViewport(width)
            object : LayoutProjection {
                @Volatile private var confirmed: ((Int,Int,Float,Boolean,String)->LayoutWire?)? = null
                override fun previousWire(w: Int, h: Int, d: Float, dark: Boolean): LayoutWire? {
                    val accept = confirmed
                    confirmed = null
                    return previousWire() ?: accept?.invoke(w,h,d,dark,projection.layoutSource())
                }
                override fun layoutSource() = projection.compactSource()
                override fun selectedSource() = projection.layoutSource()
                override fun previousWire() = projection.previousWire(epoch, owner) ?: portableViewport?.let {
                    projection.portableWire(epoch,owner,it.width,it.height,it.density,it.scale)
                }
                override fun beginHandoff(): LayoutHandoff? {
                    if (projection.selectedOwner != owner) return null
                    val cache = ReaderHtmlCache.shared
                    val token = cache.beginWire(epoch, owner, html) ?: return null
                    confirmed = ConfirmedForegroundWire.bind(this@NativeMessageBodyView,projection,owner)
                    return object : LayoutHandoff {
                        override fun stage(wire: LayoutWire) = cache.stageWire(token, wire)
                        override fun take() = cache.takeWire(token)
                    }
                }
            }
        } else {
            projection?.let {
                object : SourceProjection {
                    override fun layoutSource() = it.compactSource()
                    override fun selectedSource() = it.layoutSource()
                }
            }
        }
        displayPlainTransfer(
            html, !allowRemoteImages,
            { source ->
                Uri.parse(source).schemeSpecificPart?.let { attachments?.getAttachmentUriForContentId(it) }
                    ?.let { context.contentResolver.openInputStream(it) }
            },
            resolver::openNativePicture,
            onComplete, layoutSource, pressed?.transfer, false,
        )
    }

    fun retire() {
        onWindowedNativeTableLost = null
        nativeTableSelected = null
        nextSelectedProjectionTrace = null
        selectedWireEpoch = -1L
        pressedLayout = null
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
        clearMessage()
    }
}
