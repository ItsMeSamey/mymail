package app.smallthings.email.legacy.view

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Base64InputStream
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.jsoup.parser.Parser
import org.jsoup.parser.StreamParser

/**
 * A selected document which exceeded a compact layout limit. Its ordinary HTML is inert;
 * all image handles resolve inside this exact binding, never through the browser network stack.
 */
internal class ExtendedMessageDocument private constructor(
    val html: String,
    private val sources: Map<String, String>,
    val origin: String,
) {
    fun image(handle: String) = sources[handle]

    companion object {
        // Match the compact renderer's per-image limit; do not hand an arbitrarily large data URI to Chromium.
        private const val MAX_DATA_URI = 8 * 1024 * 1024 * 4 / 3 + 128
        private val dataImage = Regex("^data:image/(?:png|jpeg|gif|webp|avif);base64,", RegexOption.IGNORE_CASE)

        private const val MAX_IMAGE_HANDLES = 4096
        private const val POLICY = "default-src 'none'; img-src cid:; style-src 'unsafe-inline'; " +
            "base-uri 'none'; form-action 'none'; frame-src 'none'; object-src 'none'"

        /** Rewrite only original image attributes. Discard completed elements while scanning the source. */
        fun prepare(html: String, readerCss: String = "", checkActive: () -> Unit = {}): ExtendedMessageDocument {
            val id = UUID.randomUUID().toString()
            val sources = mutableMapOf<String, String>()
            val handles = mutableMapOf<String, String>()
            val edits = java.util.TreeMap<Int, Pair<Int, String>>()
            var headStart = 0
            val input = object : java.io.StringReader(html) {
                override fun read(buffer: CharArray, offset: Int, length: Int): Int {
                    checkActive()
                    return super.read(buffer, offset, length)
                }
            }
            StreamParser(Parser.htmlParser().setTrackPosition(true)).use { stream ->
                val nodes = stream.parse(input, "").iterator()
                while (nodes.hasNext()) {
                    val element = nodes.next()
                    if (element.normalName() == "head" && !element.sourceRange().isImplicit) {
                        headStart = element.sourceRange().endPos().coerceAtLeast(0)
                    }
                    if (element.normalName() == "img" && edits.size < MAX_IMAGE_HANDLES) {
                        val range = element.attributes().sourceRange("src").valueRange()
                        if (range.isTracked && range.endPos() > range.startPos()) {
                            val source = element.attr("src")
                            val allowed = source.startsWith("cid:", true) ||
                                (source.startsWith("https:", true) && ReaderImageDocument.url(source) != null) ||
                                (source.length <= MAX_DATA_URI && dataImage.containsMatchIn(source))
                            if (allowed) {
                                val handle = handles.getOrPut(source) {
                                    "cid:$id-${sources.size}".also { sources[it] = source }
                                }
                                edits[range.startPos()] = range.endPos() to handle
                            }
                        }
                    }
                    if (element.parent() != null) element.remove()
                }
            }
            val headers = "<meta http-equiv=\"Content-Security-Policy\" content=\"$POLICY\"><style>$readerCss</style>"
            edits[headStart] = headStart to headers
            val projected = buildString(html.length + headers.length) {
                var offset = 0
                for ((start, replacement) in edits) {
                    append(html, offset, start)
                    append(replacement.second)
                    offset = replacement.first
                }
                append(html, offset, html.length)
            }
            return ExtendedMessageDocument(projected, sources, "https://$id.invalid/")
        }
    }
}

/** Lives only while the selected rare document or its print job owns this instance. */
internal class ExtendedMessageView(
    context: Context,
    private val document: ExtendedMessageDocument,
    config: WebViewConfig,
    private val attachments: AttachmentResolver?,
    private val remote: ReaderImageResolver?,
    allowRemote: Boolean,
    private val onLink: (String) -> Unit,
    private val onBlocked: () -> Unit,
    private val onTarget: ((String?, String?, String?) -> Boolean)? = null,
    private val forPrint: Boolean = false,
    private var onReady: ((Throwable?) -> Unit)?,
) : WebView(context) {
    @Volatile private var retired = false
    @Volatile private var remoteAllowed = allowRemote
    private val openInline = mutableSetOf<InputStream>()
    private val notifiedBlocked = java.util.concurrent.atomic.AtomicBoolean()
    private var remainingBytes = 16L * 1024 * 1024

    private fun finish(error: Throwable?) {
        if (retired) return
        val listener = onReady
        onReady = null
        listener?.invoke(error)
    }

    init {
        isSaveEnabled = false
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        with(settings) {
            javaScriptEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            domStorageEnabled = false
            databaseEnabled = false
            setGeolocationEnabled(false)
            setSupportMultipleWindows(false)
            cacheMode = WebSettings.LOAD_NO_CACHE
            useWideViewPort = true
            loadWithOverviewMode = config.autoFitWidth
            textZoom = (config.textZoom * resources.configuration.fontScale).roundToInt()
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                if (!retired && request.isForMainFrame && request.hasGesture() &&
                    uri.scheme?.lowercase() in setOf("https", "http", "mailto", "tel")) {
                    onLink(uri.toString())
                }
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                if (retired || request.isForMainFrame || request.method != "GET") emptyResponse()
                else responseFor(document.image(request.url.toString()))

            override fun onPageCommitVisible(view: WebView, url: String) {
                if (!forPrint && url == document.origin) finish(null)
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (forPrint && url == document.origin) finish(null)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                if (request.isForMainFrame && request.url.toString() == document.origin) {
                    finish(IOException("Unable to render the extended message"))
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                finish(IOException("The extended message renderer stopped"))
                retireDocument()
                return true
            }
        }
        if (onTarget != null) setOnLongClickListener {
            val hit = hitTestResult
            when (hit?.type) {
                HitTestResult.SRC_ANCHOR_TYPE -> onTarget.invoke(hit.extra, null, null)
                HitTestResult.IMAGE_TYPE -> onTarget.invoke(null, null, hit.extra?.let(document::image))
                HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    val handler = android.os.Handler(android.os.Looper.getMainLooper()) { message ->
                        if (!retired) {
                            val info = message.data
                            onTarget.invoke(info.getString("url"), info.getString("title"), info.getString("src")?.let(document::image))
                        }
                        true
                    }
                    requestFocusNodeHref(handler.obtainMessage())
                    true
                }
                else -> false
            }
        }
        setDownloadListener { _, _, _, _, _ -> }
    }

    fun loadDocument() {
        loadDataWithBaseURL(document.origin, document.html, "text/html", "UTF-8", null)
    }

    fun showRemotePictures() {
        if (!retired && !remoteAllowed) {
            remoteAllowed = true
            loadDocument()
        }
    }

    private fun responseFor(source: String?): WebResourceResponse {
        if (retired || source == null) return emptyResponse()
        var opened: BufferedInputStream? = null
        try {
            val stream = when {
                source.startsWith("cid:", true) -> {
                    val uri = attachments?.getAttachmentUriForContentId(Uri.parse(source).schemeSpecificPart)
                    uri?.let { context.contentResolver.openInputStream(it) }
                }
                source.startsWith("data:", true) -> {
                    val encoded = source.substringAfter(',')
                    Base64InputStream(encoded.byteInputStream(Charsets.US_ASCII), Base64.DEFAULT)
                }
                remoteAllowed -> remote?.openNativePicture(source)
                else -> {
                    if (notifiedBlocked.compareAndSet(false, true)) {
                        post { if (!retired && !remoteAllowed) onBlocked() }
                    }
                    null
                }
            } ?: return emptyResponse()
            val buffered = stream.buffered()
            opened = buffered
            val mime = rasterTypes.firstOrNull { ReaderImageResolver.isRaster(buffered, it) } ?: return emptyResponse()
            synchronized(openInline) {
                if (retired) return emptyResponse()
                val guarded = object : java.io.FilterInputStream(buffered) {
                    private var imageRemaining = 8L * 1024 * 1024

                    override fun read(): Int {
                        val byte = ByteArray(1)
                        return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 0xff
                    }

                    override fun read(bytes: ByteArray, offset: Int, count: Int): Int {
                        if (count == 0) return 0
                        val budget = synchronized(openInline) {
                            if (retired) return -1
                            minOf(count.toLong(), imageRemaining, remainingBytes).also {
                                remainingBytes -= it
                            }.toInt()
                        }
                        if (budget == 0) return -1
                        var used = 0
                        try {
                            val actual = super.read(bytes, offset, budget)
                            used = actual.coerceAtLeast(0)
                            imageRemaining -= used
                            return if (retired) -1 else actual
                        } finally {
                            synchronized(openInline) { remainingBytes += budget - used }
                        }
                    }

                    override fun close() {
                        synchronized(openInline) { openInline.remove(this) }
                        super.close()
                    }
                }
                openInline += guarded
                opened = null
                return WebResourceResponse(mime, null, guarded)
            }
        } catch (_: IOException) {
            return emptyResponse()
        } catch (_: SecurityException) {
            return emptyResponse()
        } finally {
            try { opened?.close() } catch (_: IOException) {}
        }
    }

    fun retireDocument() {
        if (retired) return
        retired = true
        onReady = null
        val streams = synchronized(openInline) { openInline.toList().also { openInline.clear() } }
        if (streams.isNotEmpty()) CoroutineScope(Dispatchers.IO).launch {
            streams.forEach { try { it.close() } catch (_: IOException) {} }
        }
        stopLoading()
        (parent as? android.view.ViewGroup)?.removeView(this)
        destroy()
    }

    private fun emptyResponse() = WebResourceResponse("text/plain", "UTF-8", null)

    private companion object {
        val rasterTypes = listOf("image/png", "image/jpeg", "image/gif", "image/webp", "image/avif")
    }
}
