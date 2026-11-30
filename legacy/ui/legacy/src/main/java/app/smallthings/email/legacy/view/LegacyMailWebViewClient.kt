package app.smallthings.email.legacy.view

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Browser
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.annotation.MainThread
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.legacy.helper.ClipboardManager
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.view.MessageWebView.OnPageFinishedListener
import app.smallthings.email.legacy.logging.Log
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicIntegerArray

private const val TAG = "LegacyMailWebViewClient"

/**
 * [WebViewClient] that intercepts requests for `cid:` URIs to load the respective body part.
 */
@Suppress("TooManyFunctions")
class LegacyMailWebViewClient(
    private val clipboardManager: ClipboardManager,
    attachmentResolver: AttachmentResolver?,
    private val onPageFinishedListener: OnPageFinishedListener?,
) : WebViewClient() {

    @Volatile internal var readerImages: ReaderImageResolver? = null
    @Volatile private var resolver = attachmentResolver
    @Volatile private var retired = false
    @Volatile internal var passive = false
    @Volatile private var passiveInlineDocument: PassiveInlineDocument? = null
    @Volatile private var passiveMainFrameObservation: ((WebView, Uri, Boolean) -> Unit)? = null
    internal var onReaderCommit: ((String) -> Unit)? = null
    internal var onReaderMainFrameError: ((WebView, String) -> Unit)? = null

    @MainThread
    internal fun expectPassiveInlineDocument(web: WebView, html: String) {
        passiveInlineDocument = PassiveInlineDocument(web, html)
    }

    @MainThread
    internal fun retirePassiveInlineDocument() {
        passiveInlineDocument = null
    }

    internal fun retire() {
        retirePassiveInlineDocument()
        retired = true
        readerImages?.retire()
        readerImages = null
        passiveMainFrameObservation = null
        resolver = null
        onReaderCommit = null
        onReaderMainFrameError = null
    }

    override fun onPageCommitVisible(view: WebView, url: String) {
        super.onPageCommitVisible(view, url)
        if (!retired) onReaderCommit?.invoke(url)
    }

    @Deprecated("Deprecated in parent class")
    override fun shouldOverrideUrlLoading(webView: WebView, url: String): Boolean {
        return shouldOverrideUrlLoading(webView, Uri.parse(url))
    }

    override fun shouldOverrideUrlLoading(webView: WebView, request: WebResourceRequest): Boolean {
        return shouldOverrideUrlLoading(webView, request.url)
    }

    private fun shouldOverrideUrlLoading(webView: WebView, uri: Uri): Boolean {
        if (retired || passive) return true
        return when (uri.scheme) {
            CID_SCHEME -> {
                false
            }
            FILE_SCHEME -> {
                copyUrlToClipboard(webView.context, uri)
                true
            }
            else -> {
                openUrl(webView.context, uri)
                true
            }
        }
    }

    private fun copyUrlToClipboard(context: Context, uri: Uri) {
        val label = context.getString(R.string.webview_contextmenu_link_clipboard_label)
        clipboardManager.setText(label, uri.toString())
    }

    private fun openUrl(context: Context, uri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            putExtra(Browser.EXTRA_APPLICATION_ID, context.packageName)
            putExtra(Browser.EXTRA_CREATE_NEW_TAB, true)

            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
        }

        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Log.d(TAG, "No handler for message link")
            Toast.makeText(context, R.string.error_activity_not_found, Toast.LENGTH_LONG).show()
        }
    }

    @MainThread
    internal fun tracePassiveMainFrames(expectedUrl: String, trace: ReaderOpenQaTrace.Trace) {
        val expected = Uri.parse(expectedUrl)
        val main = Handler(Looper.getMainLooper())
        val reports = AtomicIntegerArray(PassiveMainFrameKind.entries.size)
        passiveMainFrameObservation = { web, uri, served ->
            val kind = when {
                served -> PassiveMainFrameKind.SERVED_INLINE
                uri == INLINE_METADATA_URL -> PassiveMainFrameKind.EMPTY_INLINE
                uri == expected -> PassiveMainFrameKind.EXPECTED
                else -> when (uri.scheme?.lowercase(Locale.ROOT)) {
                    "about", "data", "file", "content", "blob", "cid" -> PassiveMainFrameKind.OTHER_LOCAL
                    "http", "https", "ftp", "ws", "wss" -> PassiveMainFrameKind.REMOTE
                    else -> PassiveMainFrameKind.OTHER
                }
            }
            val previous = reports.getAndUpdate(kind.ordinal) { minOf(it + 1, QA_MAIN_FRAME_REPORT_LIMIT) }
            if (previous < QA_MAIN_FRAME_REPORT_LIMIT) {
                val interceptedAt = System.nanoTime()
                main.post {
                    if (!retired && passive) {
                        trace.markWebView(kind.phase, web, interceptedAt)
                        if (trace.includesPassiveDocumentReceipts) {
                            // Carry the generated load identity, never the intercepted request URL.
                            val kindName = kind.phase.removePrefix("qa-passive-main-frame-")
                            trace.markWebView("qa-passive-document-$kindName|$expectedUrl", web, interceptedAt)
                        }
                    }
                }
            }
        }
    }

    override fun shouldInterceptRequest(webView: WebView, request: WebResourceRequest): WebResourceResponse? {
        if (retired) return RESULT_DUMMY_RESPONSE
        if (passive) {
            if (!request.isForMainFrame) return RESULT_DUMMY_RESPONSE
            val uri = request.url
            val response = passiveInlineResponse(webView, request, uri)
            passiveMainFrameObservation?.invoke(webView, uri, response != null)
            return response ?: RESULT_DUMMY_RESPONSE
        }
        val uri = request.url

        readerImages?.intercept(request)?.let { return it }
        if (retired) return RESULT_DUMMY_RESPONSE
        return if (uri.scheme == CID_SCHEME) {
            handleCidUri(uri, webView)
        } else {
            RESULT_DO_NOT_INTERCEPT
        }
    }

    private fun passiveInlineResponse(web: WebView, request: WebResourceRequest, uri: Uri): WebResourceResponse? {
        val document = passiveInlineDocument ?: return null
        if (document.renderer !== web || uri != INLINE_METADATA_URL || request.method != "GET" || request.isRedirect) {
            return null
        }

        val bytes = document.bytes
        if (passiveInlineDocument !== document || retired || !passive) return null
        return WebResourceResponse("text/html", "utf-8", ByteArrayInputStream(bytes)).apply {
            addCacheControlHeader()
        }
    }

    private class PassiveInlineDocument(val renderer: WebView, html: String) {
        // Conversion runs only on WebView's interception worker, and each response gets its own stream.
        val bytes: ByteArray by lazy { html.toByteArray(Charsets.UTF_8) }
    }

    private fun handleCidUri(uri: Uri, webView: WebView): WebResourceResponse {
        val attachmentUri = getAttachmentUriFromCidUri(uri) ?: return RESULT_DUMMY_RESPONSE

        val context = webView.context
        val contentResolver = context.contentResolver

        @Suppress("TooGenericExceptionCaught")
        return try {
            val mimeType = contentResolver.getType(attachmentUri)
            val inputStream = contentResolver.openInputStream(attachmentUri)

            WebResourceResponse(mimeType, null, inputStream).apply {
                addCacheControlHeader()
            }
        } catch (_: Exception) {
            Log.e(TAG, "Could not load inline message attachment")
            RESULT_DUMMY_RESPONSE
        }
    }

    private fun getAttachmentUriFromCidUri(uri: Uri): Uri? {
        return uri.schemeSpecificPart
            ?.let { cid -> resolver?.getAttachmentUriForContentId(cid) }
    }

    private fun WebResourceResponse.addCacheControlHeader() {
        responseHeaders = mapOf("Cache-Control" to "no-store")
    }

    override fun onPageFinished(view: WebView, url: String) {
        super.onPageFinished(view, url)

        if (!retired) onPageFinishedListener?.onPageFinished()
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        super.onReceivedError(view, request, error)
        if (request.isForMainFrame) {
            Log.d(TAG, "Message WebView load error: %d", error.errorCode)
            if (!retired) onReaderMainFrameError?.invoke(view, request.url.toString())
        }
    }

    private enum class PassiveMainFrameKind(val phase: String) {
        SERVED_INLINE("qa-passive-main-frame-served-inline"),
        EMPTY_INLINE("qa-passive-main-frame-empty-inline"),
        EXPECTED("qa-passive-main-frame-expected"),
        OTHER_LOCAL("qa-passive-main-frame-other-local"),
        REMOTE("qa-passive-main-frame-remote"),
        OTHER("qa-passive-main-frame-other"),
    }

    companion object {
        private const val QA_MAIN_FRAME_REPORT_LIMIT = 8
        private const val CID_SCHEME = "cid"
        private const val FILE_SCHEME = "file"

        // Chromium keeps the inline body separate from this non-data-base navigation URL.
        private val INLINE_METADATA_URL = Uri.parse("data:text/html;charset=utf-8;base64,")

        private val RESULT_DO_NOT_INTERCEPT: WebResourceResponse? = null
        private val RESULT_DUMMY_RESPONSE = WebResourceResponse(null, null, null)
    }
}
