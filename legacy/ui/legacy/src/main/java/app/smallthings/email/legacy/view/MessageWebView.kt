package app.smallthings.email.legacy.view

import android.content.Context
import android.graphics.Color
import android.content.pm.PackageManager
import android.util.AttributeSet
import android.webkit.WebView
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.mail.message.reader.api.css.CssVariableNameProvider
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import app.smallthings.email.legacy.core.BuildConfig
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
    private var readerRemoteImagesAllowed = false
    private var readerSerial = 0L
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

            textZoom = config.textZoom

            // Values range from smaller than default (1.0) to double size: 0.85, 1.0, 1.15, 1.3, 1.5, 1.8, 2.0
            val fontScale = resources.configuration.fontScale
            settings.textZoom = (settings.textZoom * fontScale).roundToInt()
        }

        // Disable network images by default. This is overridden by preferences.
        blockNetworkData(true)
        setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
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
        setWebViewClient(attachmentResolver, onPageFinishedListener)
        setHtmlContent(htmlText)
    }

    internal fun displayReaderDocument(html: String, resolver: AttachmentResolver?, onCommit: () -> Unit) {
        dispatchReaderDocument(html, resolver, false, onCommit)
    }

    internal fun displayPassiveReaderDocument(html: String, onCommit: () -> Unit) {
        dispatchReaderDocument(html, null, true, onCommit)
    }

    private fun dispatchReaderDocument(html: String, resolver: AttachmentResolver?, passive: Boolean, onCommit: () -> Unit) {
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
        val darkAuthoredDocument = darkTheme && !MessageHtmlThemeSlot.isGeneratedReaderDocument(html)
        if (darkAuthoredDocument) {
            showInDarkMode()
        } else {
            showInLightMode()
        }
        val allowRemoteImages = !passive && readerRemoteImagesAllowed
        val readerHtml = MessageHtmlThemeSlot.projectReader(
            html, NativeMessageHtmlTheme.readerCanvas(colors, darkAuthoredDocument), allowRemoteImages,
        ) {
            NativeMessageHtmlTheme.css(colors, cssVariableNameProvider.blockquoteDefaultBorderLeftColor, darkTheme)
        }
        val recognizedDocument = readerHtml != null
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
        client.onReaderCommit = { url ->
            if (readerClient === client && url == documentUrl) {
                client.onReaderCommit = null
                if (passive) client.retirePassiveInlineDocument()
                committedReaderDocumentUrl = url
                if (recognizedDocument) {
                    blockNetworkData(!allowRemoteImages)
                    // Android's image gate defers CID too. This document now has its own CSP
                    // when remote images are blocked, including for renderer cache hits.
                    settings.blockNetworkImage = false
                }
                onCommit()
            }
        }
        webViewClient = client
        loadDataWithBaseURL(documentUrl, documentHtml, "text/html", "utf-8", documentUrl)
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

    fun interface OnPageFinishedListener {
        fun onPageFinished()
    }
}
