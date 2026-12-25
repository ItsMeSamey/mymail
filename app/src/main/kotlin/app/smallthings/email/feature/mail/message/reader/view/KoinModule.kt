package app.smallthings.email.legacy.view

import android.app.Application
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
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.feature.mail.message.reader.api.strategy.ReplyActionStrategy
import app.smallthings.email.legacy.helper.ReplyToParser
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.message.LegacyReplyActionStrategy
import app.smallthings.email.legacy.ui.helper.RelativeDateTimeFormatter
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.apache.commons.io.input.ReaderInputStream
import org.koin.dsl.module

// The application context is not available to every Android process during attachBaseContext.
fun initializeReaderImageStore(application: Application) {
    ReaderImageStore.from(application)
}

val viewModule = module {
    single { ReaderImageStore(context = get(), settings = { get() }) }
    single { WebViewConfigProvider(themeManager = get(), visualSettings = get()) }
    factory {
        @OptIn(ExperimentalTime::class)
        RelativeDateTimeFormatter(context = get(), clock = get())
    }
    factory { ReplyToParser() }
    factory<ReplyActionStrategy<LegacyAccount, Message>> {
        LegacyReplyActionStrategy(
            replyRoParser = get(),
        )
    }
}

/** The same Rust scene owns authored contrast and paper. */
internal object AuthoredNewsletterTheme {
    private external fun render(
        html: String, dark: Boolean, surface: Int, ink: Int, muted: Int, link: Int,
        original: Boolean,
    ): String

    @JvmOverloads
    fun project(
        html: String, dark: Boolean, surface: Int, ink: Int, mutedInk: Int, link: Int,
        originalColors: Boolean = false,
    ): String {
        MailNativeLibrary.load()
        return render(html, dark, surface, ink, mutedInk, link, originalColors)
    }
}

/**
 * A sanitized message selected for full HTML layout. Its ordinary HTML is inert;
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

/** Lives only while the selected document or its print job owns this instance. */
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
    private val notifiedBlocked = AtomicBoolean()
    private var grantJob: Job? = null
    @Volatile private var mainDocumentUrl = document.origin
    private var awaitingPictureCommit = false
    private var grantAfterFirstCommit = false
    // Requests and reads run on WebView workers. A consent reload replays inline pictures,
    // so keep reservations and refunds scoped to the navigation which opened each stream.
    private class PictureBudget(var remaining: Long = 16L * 1024 * 1024)
    private var budget = PictureBudget()

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val navigationTimeout = Runnable {
        if (!retired) {
            if (awaitingPictureCommit) {
                awaitingPictureCommit = false
                onLostAfterCommit?.invoke()
            } else if (onReady != null) {
                finish(IOException("The message renderer did not produce a frame"))
            }
        }
    }

    private fun finish(error: Throwable?) {
        main.removeCallbacks(navigationTimeout)
        if (retired) return
        val listener = onReady
        onReady = null
        listener?.invoke(error)
    }

    init {
        isSaveEnabled = false
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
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
            // Fixed-width newsletters may start scaled down to fit the reader.
            builtInZoomControls = !forPrint
            displayZoomControls = false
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
                if (retired || !isDocumentUrl(url)) return
                if (forPrint) {
                    finish(null)
                } else if (onReady != null || awaitingPictureCommit) {
                    // Some providers finish data documents without a visible commit.
                    // Wait for a drawable frame before releasing the loading cover.
                    val expected = mainDocumentUrl
                    val client = this
                    view.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) {
                            if (!retired && mainDocumentUrl == expected && (onReady != null || awaitingPictureCommit)) {
                                client.onPageCommitVisible(view, expected)
                            }
                        }
                    })
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                if (retired || !request.isForMainFrame) return
                val url = request.url.toString()
                if (awaitingPictureCommit && url == mainDocumentUrl) {
                    main.removeCallbacks(navigationTimeout)
                    awaitingPictureCommit = false
                    onLostAfterCommit?.invoke()
                } else if (!awaitingPictureCommit && isDocumentUrl(url)) {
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
        if (retired) return
        if (remoteAllowed && document.needsGrantedMarkup) {
            prepareGrant(::loadDocument)
            return
        }
        main.removeCallbacks(navigationTimeout)
        if (onReady != null || awaitingPictureCommit) {
            main.postDelayed(navigationTimeout, if (forPrint) 30_000L else 10_000L)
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
            closePictures(reload = true)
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
        // Still report blocked pictures if local attachments have exhausted the budget.
        val inline = source.startsWith("cid:", true) || source.startsWith("data:", true)
        if (!inline && (!remoteAllowed || blockedAlternative)) {
            if (notifiedBlocked.compareAndSet(false, true)) {
                post { if (!retired && !remoteAllowed) onBlocked() }
            }
            return emptyResponse()
        }
        val navigation = synchronized(openInline) {
            if (retired || budget.remaining == 0L) return emptyResponse()
            budget
        }
        var opened: InputStream? = null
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
                else -> remote?.openNativePicture(source)
            } ?: return emptyResponse()
            val input: InputStream
            val mime: String
            if (stream is ReaderImageResolver.VerifiedPicture) {
                input = stream
                opened = input
                mime = stream.mime
            } else {
                val buffered = stream.buffered()
                input = buffered
                opened = input
                mime = ReaderRaster.sniff(buffered) ?: return emptyResponse()
            }
            synchronized(openInline) {
                if (retired || navigation !== budget) return emptyResponse()
                val guarded = object : InputStream() {
                    private val single = ByteArray(1)
                    private val closed = AtomicBoolean()
                    private var imageRemaining = 8L * 1024 * 1024

                    override fun read(): Int {
                        return if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff
                    }

                    override fun read(bytes: ByteArray, offset: Int, count: Int): Int {
                        if (count == 0) return 0
                        val reserved = synchronized(openInline) {
                            if (retired || closed.get() || navigation !== budget) return -1
                            minOf(count.toLong(), imageRemaining, navigation.remaining).also {
                                navigation.remaining -= it
                            }.toInt()
                        }
                        if (reserved == 0) return -1
                        val actual = try {
                            input.read(bytes, offset, reserved)
                        } catch (error: IOException) {
                            synchronized(openInline) { navigation.remaining += reserved }
                            throw error
                        }
                        return synchronized(openInline) {
                            val used = actual.coerceAtLeast(0)
                            navigation.remaining += reserved - used
                            imageRemaining -= used
                            if (retired || closed.get() || navigation !== budget) -1 else actual
                        }
                    }

                    override fun close() {
                        if (!closed.compareAndSet(false, true)) return
                        synchronized(openInline) { openInline.remove(this) }
                        input.close()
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
        main.removeCallbacks(navigationTimeout)
        grantAfterFirstCommit = false
        grantJob?.cancel()
        grantJob = null
        onReady = null
        onLostAfterCommit = null
        closePictures(reload = false)
        if (!processGone) stopLoading()
        val container = parent as? android.view.ViewGroup
        container?.removeView(this)
        if (container is ExtendedTableViewport) (container.parent as? android.view.ViewGroup)?.removeView(container)
        destroy()
    }

    private fun closePictures(reload: Boolean) {
        val streams = synchronized(openInline) {
            if (reload) {
                budget = PictureBudget()
                remoteAllowed = true
            }
            openInline.toList().also { openInline.clear() }
        }
        if (streams.isNotEmpty()) CoroutineScope(Dispatchers.IO).launch {
            streams.forEach { try { it.close() } catch (_: IOException) {} }
        }
    }

    private fun emptyResponse() = WebResourceResponse("text/plain", "UTF-8", null)
}

internal object ReaderImageDocument {
    fun cacheKey(info: MessageViewInfo): String? {
        val message = info.message as? LocalMessage ?: return null
        val source = info.text ?: return null
        if (!info.hasExternalImages || info.cryptoResultAnnotation != null ||
            message.databaseId <= 0 || message.messagePartId <= 0
        ) return null
        return messageKey(message.makeMessageReference(), message.databaseId, message.messagePartId, source)
    }

    fun url(value: String): String? {
        val uri = value.toHttpUrlOrNull() ?: return null
        if (!uri.isHttps || uri.username.isNotEmpty() || uri.password.isNotEmpty()) return null
        return uri.newBuilder().fragment(null).build().toString()
    }

    fun messageKey(reference: MessageReference, databaseId: Long, messagePartId: Long, source: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(source.toByteArray())
        return reference.toIdentityString() + ":" + databaseId + ":" + messagePartId + ":" +
            digest.toHexString()
    }
}
