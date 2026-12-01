package app.smallthings.email.legacy.view

import android.content.Context
import android.graphics.Color
import android.content.pm.PackageManager
import android.util.AttributeSet
import android.content.res.Configuration
import android.view.View
import android.view.ViewTreeObserver
import android.webkit.WebView
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.mail.message.reader.api.css.CssVariableNameProvider
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import kotlin.math.roundToInt
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.android.common.view.showInDarkMode
import app.smallthings.email.core.android.common.view.showInLightMode
import app.smallthings.email.core.android.webkit.EmailWebViewSettings
import app.smallthings.email.legacy.logging.Log
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

private const val TAG = "MessageWebView"

class MessageWebView : WebView, KoinComponent, EmailWebViewSettings {
    constructor(context: Context) : super(context)
    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
    constructor(context: Context, attrs: AttributeSet?, defStyle: Int) : super(context, attrs, defStyle)

    private val webViewClientFactory: WebViewClientFactory by inject()
    private val cssVariableNameProvider: CssVariableNameProvider by inject()

    private var readerClient: LegacyMailWebViewClient? = null
    internal var onReaderDocumentFailure: (() -> Unit)? = null
    internal var onReaderImageMissing: (() -> Unit)? = null
    private var readerRemoteImagesAllowed = false
    private var readerSerial = 0L
    // The selected container exclusively leases this view for one bound body. Clear before re-lease.
    private var selectedProjection: SelectedProjection? = null

    private class PlainProjection(
        val url: String,
        val client: LegacyMailWebViewClient,
        val source: String,
        val projected: String,
        val recipe: ReaderProjectionRecipe,
        val config: Configuration,
        val webConfig: WebViewConfig,
        val textZoom: Int,
        val fromSwipePreview: Boolean,
    )

    private var configuredFor: WebViewConfig? = null
    private var pendingPlain: PlainProjection? = null
    private var passivePlain: PlainProjection? = null
    private var selectedPlain: (() -> Boolean)? = null
    private var promotedOwner: (() -> Boolean)? = null
    private var cancelPromotionLayout: (() -> Unit)? = null
    private var passiveWidth = 0
    private class PressedLayout(val document: PlainProjection, val unchanged: () -> Boolean)
    private var earlyLayout: PressedLayout? = null
    private var earlyFrame: androidx.core.view.OneShotPreDrawListener? = null
    private fun currentPressedDocument(): PlainProjection? {
        val document = pendingPlain ?: passivePlain?.takeIf { it.url == committedReaderDocumentUrl }
        return document?.takeIf { it.client === readerClient && webViewClient === it.client &&
            it.config == resources.configuration && it.webConfig == configuredFor && it.textZoom == settings.textZoom }
    }

    internal val hasSubmittedPressedPlain: Boolean get() = currentPressedDocument() != null
    internal val pendingPressedCommit: Boolean get() = pendingPlain != null

    internal fun observePressedParentLayout(body: View, laidOut: () -> Unit) {
        val window = windowToken ?: return
        val attach = windowAttachCount
        val document = currentPressedDocument() ?: return
        val views = generateSequence(this as View) { it.parent as? View }.toList()
        val viewport = views.firstOrNull { it.id == app.smallthings.email.android.R.id.message_scrollview } ?: return
        val parentColumn = views.take(views.indexOf(viewport) + 1)
        fun stable() = windowToken === window && windowAttachCount == attach && parent === body && hasWindowFocus() &&
            parentColumn.all { it.isAttachedToWindow && it.isLaidOut && !it.isLayoutRequested && it.visibility != GONE } &&
            width > 0 && height > 0
        earlyFrame = androidx.core.view.OneShotPreDrawListener.add(this) {
            earlyFrame = null
            if (stable() && currentPressedDocument() === document) {
                val bounds = parentColumn.map { android.graphics.Rect(it.left, it.top, it.right, it.bottom) }
                val scrollY = viewport.scrollY
                // Native geometry can precede Chromium's commit. Only that exact committed
                // projection may consume this stamp during the authoritative selected bind.
                earlyLayout = PressedLayout(document) {
                    stable() && viewport.scrollY == scrollY && parentColumn.indices.all { index ->
                        val rect = bounds[index]
                        val view = parentColumn[index]
                        rect.left == view.left && rect.top == view.top && rect.right == view.right && rect.bottom == view.bottom
                    }
                }
                laidOut()
            }
        }
    }

    internal fun reserveCommittedPlain(stagedWidth: Int, current: () -> Boolean): Boolean {
        val plain = passivePlain ?: return false
        if (plain.url != committedReaderDocumentUrl || stagedWidth <= 0 || !current()) return false
        selectedPlain = current
        passiveWidth = stagedWidth
        return true
    }

    internal val schedulingPlainPromotion: Boolean get() = cancelPromotionLayout != null
    internal val confirmingPlainPromotion: Boolean get() = promotedOwner != null
    internal val readerWindowAttachmentCount: Int get() = windowAttachCount

    internal fun promotionInvalidated(): Boolean {
        val owner = promotedOwner ?: return false
        promotedOwner = null
        return !owner()
    }

    private fun clearPlainPromotion() {
        cancelPromotionLayout?.invoke()
        cancelPromotionLayout = null
        earlyFrame?.removeListener()
        earlyFrame = null
        earlyLayout = null
        pendingPlain = null
        passivePlain = null
        selectedPlain = null
        promotedOwner = null
        passiveWidth = 0
    }
    var committedReaderDocumentUrl: String? = null
        private set

    override var loadWithOverviewMode: Boolean
        get() = settings.loadWithOverviewMode
        set(value) {
            settings.loadWithOverviewMode = value
        }

    override fun blockNetworkData(shouldBlockNetworkData: Boolean) {
        // Images with content: URIs will not be blocked, nor will network images that are already in the WebView cache.
        try {
            settings.blockNetworkLoads = shouldBlockNetworkData
        } catch (e: SecurityException) {
            Log.e(TAG, e, "Failed to unblock network loads. Missing INTERNET permission?")
        }
    }

    override fun configure(config: WebViewConfig) {
        configuredFor = config
        isVerticalScrollBarEnabled = true
        scrollBarStyle = SCROLLBARS_INSIDE_OVERLAY
        isLongClickable = true

        // Do not force a view-specific hardware layer. Long messages can make this WebView taller than the
        // device's maximum GPU texture size, causing WebView to crash while creating the layer.
        setLayerType(LAYER_TYPE_NONE, null)

        configureDarkLightMode(this, config)

        with(settings) {
            setSupportZoom(true)
            builtInZoomControls = true
            useWideViewPort = true

            loadWithOverviewMode = config.autoFitWidth

            displayZoomControls = !supportsMultiTouch

            javaScriptEnabled = false
            loadsImagesAutomatically = true

            overScrollMode = OVER_SCROLL_NEVER

            // Set the embedder zoom even when the provider already reports the same percentage.
            textZoom = (config.textZoom * resources.configuration.fontScale).roundToInt()
        }

        // Disable network images by default. This is overridden by preferences.
        blockNetworkData(true)
        setWebContentsDebuggingEnabled(BuildConfig.FEATURE_DEBUG)
    }

    private fun configureDarkLightMode(
        webView: WebView,
        config: WebViewConfig,
    ) {
        if (config.useDarkMode) {
            webView.showInDarkMode()
        } else {
            webView.showInLightMode()
        }
    }

    private val supportsMultiTouch by lazy(LazyThreadSafetyMode.NONE) {
        val packageManager = context.packageManager
        packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN_MULTITOUCH) ||
            packageManager.hasSystemFeature(PackageManager.FEATURE_FAKETOUCH_MULTITOUCH_DISTINCT)
    }

    fun displayHtmlContentWithInlineAttachments(
        htmlText: String,
        attachmentResolver: AttachmentResolver?,
        onPageFinishedListener: OnPageFinishedListener?,
    ) {
        selectedProjection = null
        setWebViewClient(attachmentResolver, onPageFinishedListener)
        setHtmlContent(htmlText)
    }

    internal fun displayReaderDocument(html: String, resolver: AttachmentResolver?, onCommit: () -> Unit) {
        dispatchReaderDocument(html, resolver, false, onCommit)
    }

    internal fun displayReaderDocument(html: String, resolver: AttachmentResolver?, images: ReaderImageDocument?, onCommit: () -> Unit) {
        dispatchReaderDocument(html, resolver, false, onCommit, images = images)
    }

    internal fun displayPreparedReaderDocument(
        html: String,
        resolver: AttachmentResolver?,
        projection: ReaderWorkerProjection.Prepared,
        trace: ReaderOpenQaTrace.Trace?,
        images: ReaderImageDocument? = null,
        onCommit: () -> Unit,
    ) {
        dispatchReaderDocument(html, resolver, false, onCommit, projection = projection, projectionTrace = trace, images = images)
    }

    internal fun displayPassiveReaderDocument(
        html: String,
        allowSwipePlainPromotion: Boolean = false,
        projection: PassiveReaderProjection? = null,
        onCommit: () -> Unit,
    ) {
        dispatchReaderDocument(html, null, true, onCommit, permitSwipePlain = allowSwipePlainPromotion, passiveProjection = projection)
    }

    internal fun displayPressedPlainDocument(html: String) {
        dispatchReaderDocument(html, null, true, onCommit = {}, permitPlain = true)
    }

    private fun dispatchReaderDocument(
        html: String,
        resolver: AttachmentResolver?,
        passive: Boolean,
        onCommit: () -> Unit,
        permitPlain: Boolean = false,
        permitSwipePlain: Boolean = false,
        projection: ReaderWorkerProjection.Prepared? = null,
        projectionTrace: ReaderOpenQaTrace.Trace? = null,
        passiveProjection: PassiveReaderProjection? = null,
        images: ReaderImageDocument? = null,
    ) {
        // Both the ordinary passive reader and the row-press probe bypass selected caching.
        if (passive) selectedProjection = null
        val prior = passivePlain
        val owner = selectedPlain
        val previousWidth = passiveWidth
        val previousUrl = committedReaderDocumentUrl
        val early = earlyLayout?.takeIf { it.document === prior && prior?.client === readerClient }?.unchanged
        val rowTrace = if (permitPlain) ReaderOpenQaTrace.contextTrace() else null
        clearPlainPromotion()
        committedReaderDocumentUrl = null
        readerClient?.retire()
        val client = webViewClientFactory.create(resolver, null)
        client.passive = passive
        readerClient = client
        // An opaque about: URL keeps relative references off the network. Both virtual history URL
        // and base identify this navigation on providers that report either in the commit callback.
        val documentUrl = "about:blank?email-reader=" + (++readerSerial)
        if (passive) ReaderOpenQaTrace.contextTrace()?.let { client.tracePassiveMainFrames(documentUrl, it) }
        setBackgroundColor(Color.TRANSPARENT)
        val colors = context.nativeColorScheme()
        val darkTheme = context.nativeThemeIsDark()
        // Generated messages already use the window palette. Let WebView adapt sender HTML
        // on providers that support it, including its normal handling of author dark styles.
        val previous = selectedProjection?.takeIf { it.source === html }
        val generatedDocument = previous?.generatedDocument ?: MessageHtmlThemeSlot.isGeneratedReaderDocument(html)
        val darkAuthoredDocument = darkTheme && !generatedDocument
        if (darkAuthoredDocument) {
            showInDarkMode()
        } else {
            showInLightMode()
        }
        val allowRemoteImages = !passive && readerRemoteImagesAllowed
        val recipe = ReaderProjectionRecipe(
            canvasCss = NativeMessageHtmlTheme.readerCanvas(colors, darkAuthoredDocument),
            generatedCss = if (generatedDocument) {
                NativeMessageHtmlTheme.css(colors, cssVariableNameProvider.blockquoteDefaultBorderLeftColor, darkTheme)
            } else {
                null
            },
            darkTheme = darkTheme,
            allowRemoteImages = allowRemoteImages,
        )
        val webConfig = configuredFor
        val committedPlain = prior?.takeIf {
            !passive && !allowRemoteImages && owner != null && it.url == previousUrl &&
                it.config == resources.configuration && it.webConfig == webConfig && it.textZoom == settings.textZoom &&
                owner() && (!it.fromSwipePreview || resolver?.hasContentIds() != true) &&
                (it.source === html || it.fromSwipePreview && it.source == html)
        }
        val readerHtml = if (committedPlain != null && committedPlain.recipe == recipe) {
            // Only the projection bytes are retained as selected content. DOM ownership still
            // requires the selected-parent fence below.
            committedPlain.projected.also {
                selectedProjection = SelectedProjection(html, generatedDocument, committedPlain.recipe, it)
            }
        } else if (previous != null && previous.recipe == recipe) {
            previous.html
        } else {
            selectedProjection = null
            val prepared = if (passive) passiveProjection?.take(html, recipe) else projection?.forReader(html, recipe)
            if (prepared != null) projectionTrace?.markWebView("rich-projection-transferred", this)
            (prepared ?: recipe.project(html))?.also { projected ->
                if (!passive) selectedProjection = SelectedProjection(html, generatedDocument, recipe, projected)
            }
        }
        val recognizedDocument = readerHtml != null
        if (recognizedDocument && !passive && images != null) {
            client.readerImages = ReaderImageResolver(context, images, allowRemoteImages) {
                post {
                    if (readerClient === client && committedReaderDocumentUrl == documentUrl) onReaderImageMissing?.invoke()
                }
            }
        }
        if (owner != null && committedPlain != null && committedPlain.projected == readerHtml) {
            blockNetworkData(true)
            settings.blockNetworkImage = true
            webViewClient = client
            // The selected renderer was just moved into its final parent. Fence its real layout,
            // even if the old parent happened to give it the same dimensions.
            val selectedParent = parent
            val selectedWindow = windowToken
            val attachCount = windowAttachCount
            val observer = viewTreeObserver
            fun stillCurrent() = isAttachedToWindow && selectedWindow != null && windowToken === selectedWindow &&
                selectedParent is View && parent === selectedParent && selectedParent.isLaidOut &&
                !selectedParent.isLayoutRequested && isLaidOut && !isLayoutRequested && width == previousWidth &&
                width > 0 && height > 0 && owner() && committedPlain.config == resources.configuration &&
                committedPlain.webConfig == configuredFor && committedPlain.textZoom == settings.textZoom &&
                context.nativeThemeIsDark() == darkTheme && context.nativeColorScheme() == colors &&
                (!committedPlain.fromSwipePreview || hasWindowFocus() && windowAttachCount == attachCount &&
                    resolver?.hasContentIds() != true)
            fun promote(valid: () -> Boolean) {
                committedReaderDocumentUrl = committedPlain.url
                promotedOwner = valid
                settings.blockNetworkImage = false
                ReaderOpenQaTrace.markContext(
                    if (committedPlain.fromSwipePreview) "swipe-plain-promotion-laid-out" else "row-plain-promotion-laid-out",
                )
                onCommit()
            }
            if (early != null && early() && stillCurrent()) {
                promote { early() && stillCurrent() }
                return
            }
            val listener = object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (readerClient !== client) return true
                    cancelPromotionLayout?.invoke()
                    cancelPromotionLayout = null
                    if (!stillCurrent()) {
                        displayReaderDocument(html, resolver, onCommit)
                        ReaderOpenQaTrace.markContext(
                            if (committedPlain.fromSwipePreview) "swipe-promotion-fallback-load-dispatched"
                            else "row-promotion-fallback-load-dispatched",
                        )
                        return true
                    }
                    promote(::stillCurrent)
                    return true
                }
            }
            cancelPromotionLayout = {
                val tree = if (observer.isAlive) observer else viewTreeObserver
                if (tree.isAlive) tree.removeOnPreDrawListener(listener)
            }
            observer.addOnPreDrawListener(listener)
            invalidate()
            return
        }
        val documentHtml = if (passive) {
            // Passive loading requires the projected copy carrying the reader's image policy.
            checkNotNull(readerHtml) { "Passive reader requires a projected document" }
        } else {
            readerHtml ?: html
        }
        if (passive) client.expectPassiveInlineDocument(this, documentHtml)
        // Keep the old document fail-closed until this navigation owns the renderer.
        blockNetworkData(true)
        settings.blockNetworkImage = true
        // Swipe and selected extraction can yield separate immutable copies of the same document.
        // Keep both comparisons bounded and leave the pressed-row identity check unchanged.
        val boundedSwipe = permitSwipePlain && html.length <= 16_384 && readerHtml != null && readerHtml.length <= 32_768
        val plainAtDispatch = if ((permitPlain || boundedSwipe) && readerHtml != null && webConfig != null && generatedDocument) {
            PlainProjection(
                documentUrl, client, html, readerHtml, recipe, Configuration(resources.configuration), webConfig,
                settings.textZoom, fromSwipePreview = boundedSwipe,
            )
        } else null
        val failure = onReaderDocumentFailure
        if (!passive && failure != null) {
            client.onReaderMainFrameError = { view, url ->
                if (view === this && readerClient === client && url == documentUrl) {
                    // An error page may later commit with the same URL. It cannot satisfy the reader fence.
                    client.retire()
                    failure()
                }
            }
        }
        client.onReaderCommit = { url ->
            if (readerClient === client && url == documentUrl) {
                client.onReaderCommit = null
                client.onReaderMainFrameError = null
                if (passive) client.retirePassiveInlineDocument()
                pendingPlain = null
                committedReaderDocumentUrl = url
                if (plainAtDispatch != null && plainAtDispatch.config == resources.configuration &&
                    plainAtDispatch.webConfig == configuredFor && plainAtDispatch.textZoom == settings.textZoom
                ) {
                    passivePlain = plainAtDispatch
                }
                if (recognizedDocument) {
                    client.readerImages?.activate()
                    blockNetworkData(!allowRemoteImages)
                    // Android's image gate defers CID too. This document now has its own CSP
                    // when remote images are blocked, including for renderer cache hits.
                    settings.blockNetworkImage = false
                }
                rowTrace?.markWebView("row-passive-matching-commit", this)
                onCommit()
            }
        }
        webViewClient = client
        rowTrace?.markWebView("row-passive-load-dispatched", this)
        loadDataWithBaseURL(documentUrl, documentHtml, "text/html", "utf-8", documentUrl)
        if (plainAtDispatch != null && readerClient === client && committedReaderDocumentUrl != documentUrl) {
            pendingPlain = plainAtDispatch
        }
        resumeTimers()
    }

    internal fun setReaderNetworkAllowed(allow: Boolean) {
        readerRemoteImagesAllowed = allow
        if (!allow) {
            settings.blockNetworkImage = true
            blockNetworkData(true)
        }
    }

    internal fun retireReaderDocument() {
        onReaderImageMissing = null
        onReaderDocumentFailure = null
        clearPlainPromotion()
        selectedProjection = null
        visibility = INVISIBLE
        committedReaderDocumentUrl = null
        readerClient?.retire()
        readerClient = null
        setReaderNetworkAllowed(false)
        stopLoading()
        clearFocus()
        setFindListener(null)
        setOnLongClickListener(null)
        setOnContextClickListener(null)
    }

    private fun setWebViewClient(
        attachmentResolver: AttachmentResolver?,
        onPageFinishedListener: OnPageFinishedListener?,
    ) {
        val webViewClient = webViewClientFactory.create(attachmentResolver, onPageFinishedListener)
        setWebViewClient(webViewClient)
    }

    private fun setHtmlContent(htmlText: String) {
        val colors = context.nativeColorScheme()
        val themedHtml = MessageHtmlThemeSlot.project(
            htmlText,
            NativeMessageHtmlTheme.css(colors, cssVariableNameProvider.blockquoteDefaultBorderLeftColor),
        )
        loadDataWithBaseURL("about:blank", themedHtml, "text/html", "utf-8", null)
        resumeTimers()
    }

    private class SelectedProjection(
        val source: String,
        val generatedDocument: Boolean,
        val recipe: ReaderProjectionRecipe,
        val html: String,
    )

    fun interface OnPageFinishedListener {
        fun onPageFinished()
    }
}
