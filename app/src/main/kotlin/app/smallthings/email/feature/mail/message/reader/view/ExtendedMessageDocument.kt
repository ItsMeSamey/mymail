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
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.commons.io.input.ReaderInputStream

/**
 * A selected document which exceeded a compact layout limit. Its ordinary HTML is inert;
 * all image handles resolve inside this exact binding, never through the browser network stack.
 */
internal class ExtendedMessageDocument private constructor(
    val html: String,
    private val sources: Map<String, String>,
    val origin: String,
    private val blockedAlternativePrefix: String?,
    val needsGrantedMarkup: Boolean,
) {
    fun isBlockedAlternative(handle: String): Boolean = blockedAlternativePrefix?.let { handle.startsWith(it) } == true

    /** Called on a worker, only after permission for this binding. Both documents share the exact handle map. */
    fun forGrantedPictures(): ExtendedMessageDocument {
        if (!needsGrantedMarkup) return this
        val prefix = checkNotNull(blockedAlternativePrefix)
        val authorized = html.replace(prefix, prefix.removeSuffix("b-"))
        return ExtendedMessageDocument(authorized, sources, origin, prefix, false)
    }

    fun image(handle: String) = sources[handle]

    companion object {
        fun prepare(
            html: String,
            readerCss: String = "",
            blockedReader: Boolean = false,
            checkActive: () -> Unit = {},
        ): ExtendedMessageDocument {
            checkActive()
            MailNativeLibrary.load()
            val job = ExtendedProjection(checkActive)
            val markup = job.project(html, readerCss, job.id, blockedReader)
            return ExtendedMessageDocument(
                markup, job.sources, "https://${job.id}.invalid/",
                "cid:${job.id}-b-".takeIf { job.corrected }, job.corrected,
            )
        }
    }
}

/** Private to one worker and one navigation origin. Neither callbacks nor the
 * cancellation probe escape into a mounted document. */
private class ExtendedProjection(private val checkActive: () -> Unit) {
    val id = UUID.randomUUID().toString()
    val sources = mutableMapOf<String, String>()
    var corrected = false
        private set

    external fun project(html: String, css: String, id: String, blocked: Boolean): String

    @Suppress("unused") // JNI synchronous callback; platform URL policy is shared with the compact reader.
    private fun visit(value: String?, index: Int): Boolean {
        if (index < 0) {
            checkActive()
        } else if (value != null) {
            if (value.startsWith("https:", true) && ReaderImageDocument.url(value) == null) return false
            sources["cid:$id-$index"] = value
        } else {
            sources["cid:$id-b-$index"] = sources.getValue("cid:$id-$index")
            corrected = true
        }
        return true
    }
}

/** Lives only while the selected rare document or its print job owns this instance. */
internal class ExtendedMessageView(
    context: Context,
    @Volatile private var document: ExtendedMessageDocument,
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
    internal var onLostAfterCommit: (() -> Unit)? = null
    @Volatile private var retired = false
    @Volatile private var remoteAllowed = allowRemote
    private val openInline = mutableSetOf<InputStream>()
    private val notifiedBlocked = java.util.concurrent.atomic.AtomicBoolean()
    private var grantJob: Job? = null
    private var mainDocumentUrl = document.origin
    private var awaitingPictureCommit = false
    private var grantAfterFirstCommit = false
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

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (retired || request.method != "GET") return emptyResponse()
                val url = request.url.toString()
                if (request.isForMainFrame) {
                    // loadDataWithBaseURL supplies the bytes internally. Some WebViews intercept its
                    // empty data URL before committing the document under its per-message base URL.
                    return if (isDocumentUrl(url)) null else emptyResponse()
                }
                val active = document
                return responseFor(active.image(url), active.isBlockedAlternative(url))
            }

            override fun onPageCommitVisible(view: WebView, url: String) {
                if (!forPrint && isDocumentUrl(url)) {
                    // The provider can confirm either the base URL or its empty-data alias.
                    awaitingPictureCommit = false
                    finish(null)
                    if (grantAfterFirstCommit) {
                        grantAfterFirstCommit = false
                        showRemotePictures()
                    }
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (forPrint && isDocumentUrl(url)) finish(null)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                if (retired || !request.isForMainFrame) return
                val url = request.url.toString()
                if (awaitingPictureCommit && url == mainDocumentUrl) {
                    awaitingPictureCommit = false
                    onLostAfterCommit?.invoke()
                } else if (isDocumentUrl(url)) {
                    finish(IOException("Unable to render the extended message"))
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                if (retired) return true
                val pending = onReady
                val lost = onLostAfterCommit
                retireDocument(processGone = true)
                if (pending != null) pending(IOException("The extended message renderer stopped")) else lost?.invoke()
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

    internal fun documentHeightPx() = computeVerticalScrollRange()

    override fun onScrollChanged(left: Int, top: Int, oldLeft: Int, oldTop: Int) {
        super.onScrollChanged(left, top, oldLeft, oldTop)
        (parent as? ExtendedTableViewport)?.browserScrolled(top, oldTop)
    }

    private fun isDocumentUrl(url: String): Boolean =
        url == mainDocumentUrl || url.equals("data:text/html;charset=utf-8;base64,", ignoreCase = true)

    private fun prepareGrant(ready: () -> Unit) {
        if (retired || grantJob != null) return
        val source = document
        grantJob = CoroutineScope(Dispatchers.Main.immediate).launch {
            val next = withContext(Dispatchers.Default) { source.forGrantedPictures() }
            if (!retired && document === source) {
                document = next
                grantJob = null
                ready()
            }
        }
    }

    fun loadDocument() {
        if (remoteAllowed && document.needsGrantedMarkup) {
            prepareGrant(::loadDocument)
            return
        }
        loadDataWithBaseURL(mainDocumentUrl, document.html, "text/html", "UTF-8", null)
    }

    fun showRemotePictures() {
        if (!retired && !remoteAllowed) {
            // The selected reader must finish its first navigation before starting the consent reload.
            if (onReady != null && onLostAfterCommit != null) {
                grantAfterFirstCommit = true
                return
            }
            if (document.needsGrantedMarkup) {
                prepareGrant(::showRemotePictures)
                return
            }
            remoteAllowed = true
            if (onReady == null && onLostAfterCommit != null) {
                // Keep the same origin and path. Only the new navigation can identify a failed consent reload.
                mainDocumentUrl = document.origin + "?pictures=1"
                awaitingPictureCommit = true
            }
            loadDocument()
        }
    }

    private fun responseFor(source: String?, blockedAlternative: Boolean): WebResourceResponse {
        if (retired || source == null) return emptyResponse()
        var opened: BufferedInputStream? = null
        try {
            val stream = when {
                source.startsWith("cid:", true) -> {
                    val uri = attachments?.getAttachmentUriForContentId(Uri.parse(source).schemeSpecificPart)
                    uri?.let { context.contentResolver.openInputStream(it) }
                }
                source.startsWith("data:", true) -> {
                    val payload = StringReader(source).apply { skip((source.indexOf(',') + 1).toLong()) }
                    val encoded = ReaderInputStream.builder().setReader(payload).setCharset(Charsets.US_ASCII).get()
                    Base64InputStream(encoded, Base64.DEFAULT)
                }
                remoteAllowed && !blockedAlternative -> remote?.openNativePicture(source)
                else -> {
                    if (notifiedBlocked.compareAndSet(false, true)) {
                        post { if (!retired && !remoteAllowed) onBlocked() }
                    }
                    null
                }
            } ?: return emptyResponse()
            val buffered = stream.buffered()
            opened = buffered
            val mime = ReaderRaster.sniff(buffered) ?: return emptyResponse()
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

    fun retireDocument(processGone: Boolean = false) {
        if (retired) return
        retired = true
        grantAfterFirstCommit = false
        grantJob?.cancel()
        grantJob = null
        onReady = null
        onLostAfterCommit = null
        val streams = synchronized(openInline) { openInline.toList().also { openInline.clear() } }
        if (streams.isNotEmpty()) CoroutineScope(Dispatchers.IO).launch {
            streams.forEach { try { it.close() } catch (_: IOException) {} }
        }
        if (!processGone) stopLoading()
        val container = parent as? android.view.ViewGroup
        container?.removeView(this)
        if (container is ExtendedTableViewport) (container.parent as? android.view.ViewGroup)?.removeView(container)
        destroy()
    }

    private fun emptyResponse() = WebResourceResponse("text/plain", "UTF-8", null)
}
