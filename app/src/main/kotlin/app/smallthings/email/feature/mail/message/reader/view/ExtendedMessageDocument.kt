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
import java.io.StringReader
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.commons.io.input.ReaderInputStream
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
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
        // Match the compact renderer's per-image limit; do not hand an arbitrarily large data URI to Chromium.
        private const val MAX_DATA_URI = 8 * 1024 * 1024 * 4 / 3 + 128
        private val dataImage = Regex("^data:image/(?:png|jpeg|gif|webp|avif);base64,", RegexOption.IGNORE_CASE)

        private const val MAX_IMAGE_HANDLES = 4096
        private const val MAX_ALTERNATIVE_DOCUMENT = 384 * 1024
        private const val MAX_ALTERNATIVES = 128
        private val inlineRadius = Regex("""(?:^|;)\s*border-(?:(?:top|bottom)-(?:left|right)-|(?:start|end)-(?:start|end)-)?radius\s*:""", RegexOption.IGNORE_CASE)
        private val canvasInk = Regex("#[0-9a-f]{8}")
        private const val POLICY = "default-src 'none'; img-src cid:; style-src 'unsafe-inline'; " +
            "base-uri 'none'; form-action 'none'; frame-src 'none'; object-src 'none'"

        private fun hasSimpleInlineRadius(style: String): Boolean =
            style.length <= 1024 && style.none { it == '"' || it == '\'' || it == '(' || it == '\\' || it == '/' } &&
                inlineRadius.containsMatchIn(style)

        /** Rewrite only original image attributes. Discard completed elements while scanning the source. */
        fun prepare(
            html: String,
            readerCss: String = "",
            blockedReader: Boolean = false,
            checkActive: () -> Unit = {},
        ): ExtendedMessageDocument {
            val id = UUID.randomUUID().toString()
            val prefix = "cid:$id-"
            val blockedPrefix = "${prefix}b-"
            val canMark = blockedReader && html.length <= MAX_ALTERNATIVE_DOCUMENT
            var alternatives = 0
            val sources = mutableMapOf<String, String>()
            val handles = mutableMapOf<String, String>()
            val edits = java.util.TreeMap<Int, Pair<Int, String>>()
            var imageEdits = 0
            var headStart = 0
            var rootTagEnd = -1
            val paper = ExtendedPaperCoverage()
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
                    paper.closeElement(element)
                    if (element.normalName() == "html" && !element.sourceRange().isImplicit) {
                        rootTagEnd = element.sourceRange().endPos() - 1
                    }
                    if (element.normalName() == "head" && !element.sourceRange().isImplicit) {
                        headStart = element.sourceRange().endPos().coerceAtLeast(0)
                    }
                    if (element.hasAttr("data-email-reader-canvas-ink")) {
                        val ink = element.attr("data-email-reader-canvas-ink")
                        if (canvasInk.matches(ink)) {
                            val declaration = "color:$ink !important"
                            if (element.hasAttr("style")) {
                                val value = element.attributes().sourceRange("style").valueRange()
                                if (value.isTracked) edits[value.endPos()] = value.endPos() to ";$declaration"
                            } else {
                                val end = element.sourceRange().endPos() - 1
                                if (end in html.indices && html[end] == '>') edits[end] = end to " style=\"$declaration\""
                            }
                        }
                    }
                    if (element.normalName() == "img" && imageEdits < MAX_IMAGE_HANDLES) {
                        val range = element.attributes().sourceRange("src").valueRange()
                        if (range.isTracked && range.endPos() > range.startPos()) {
                            val source = element.attr("src")
                            val allowed = source.startsWith("cid:", true) ||
                                (source.startsWith("https:", true) && ReaderImageDocument.url(source) != null) ||
                                (source.length <= MAX_DATA_URI && dataImage.containsMatchIn(source))
                            if (allowed) {
                                val handle = handles.getOrPut(source) {
                                    "$prefix${handles.size}".also { sources[it] = source }
                                }
                                val mark = canMark && alternatives < MAX_ALTERNATIVES && source.startsWith("https:", true) &&
                                    element.hasAttr("style") && element.attr("alt").isNotBlank() &&
                                    hasSimpleInlineRadius(element.attr("style"))
                                val emitted = if (mark) {
                                    alternatives++
                                    (blockedPrefix + handle.removePrefix(prefix)).also { sources[it] = source }
                                } else handle
                                edits[range.startPos()] = range.endPos() to emitted
                                imageEdits++
                            }
                        }
                    }
                    if (element.parent() != null) element.remove()
                }
            }
            if (paper.ownsCanvas && rootTagEnd in html.indices && html[rootTagEnd] == '>') {
                edits[rootTagEnd] = rootTagEnd to " data-email-extended-paper"
            }
            val headerStart = "<meta http-equiv=\"Content-Security-Policy\" content=\"$POLICY\"><style>"
            val headerEnd = "</style>"
            // The stylesheet matches the blocked prefix without embedding the full grant substitution token.
            val rule = if (alternatives == 0) "" else """img[src^="${blockedPrefix.dropLast(1)}"]{border-radius:0!important}"""
            val corrected = alternatives > 0 && id !in html && id !in readerCss &&
                html.length.toLong() + headerStart.length + readerCss.length + rule.length + headerEnd.length +
                    edits.entries.sumOf { (start, edit) -> edit.second.length.toLong() - (edit.first - start) } <= MAX_ALTERNATIVE_DOCUMENT
            val activeRule = if (corrected) rule else ""
            val headers = "$headerStart$readerCss$activeRule$headerEnd"
            edits[headStart] = headStart to headers
            val projected = buildString(html.length + headers.length) {
                var offset = 0
                for ((start, replacement) in edits) {
                    append(html, offset, start)
                    if (!corrected && alternatives > 0 && replacement.second.startsWith(blockedPrefix)) {
                        append(prefix).append(replacement.second, blockedPrefix.length, replacement.second.length)
                    } else append(replacement.second)
                    offset = replacement.first
                }
                append(html, offset, html.length)
            }
            if (!corrected && alternatives > 0) sources.keys.removeAll { it.startsWith(blockedPrefix) }
            return ExtendedMessageDocument(projected, sources, "https://$id.invalid/", blockedPrefix.takeIf { corrected }, corrected)
        }
    }
}

/**
 * A dominant opaque sender table can rely on the browser's paired default paper and ink even
 * without specifying a foreground. Read the direct text while the existing stream releases nodes.
 */
private class ExtendedPaperCoverage {
    private val children = java.util.IdentityHashMap<Element, Long>()
    private var bodyText = 0L
    private var whiteTableText = 0L
    private var hasUnpairedSurface = false
    val ownsCanvas: Boolean get() = !hasUnpairedSurface && bodyText > 0 && whiteTableText * 10 >= bodyText * 9

    fun closeElement(element: Element) {
        if (hasUnpairedSurface) return
        // An unrelated dark surface without its own ink may depend on the native light default.
        // Leave the existing palette in place if the sender's other paint cannot be paired.
        if (element.normalName() == "style" && !safeStylesheet(element.data()) ||
            element.hasAttr("style") && !safeDeclarations(element.attr("style")) ||
            element.hasAttr("background") ||
            element.hasAttr("bgcolor") && element.attr("bgcolor").trim().lowercase() !in WHITE &&
                !hasIndependentInk(element.attr("style")) && !element.hasAttr("text")
        ) {
            hasUnpairedSurface = true
            children.clear()
            return
        }
        var count = children.remove(element) ?: 0L
        for (i in 0 until element.childNodeSize()) {
            val text = element.childNode(i) as? TextNode ?: continue
            count += text.wholeText.count { !it.isWhitespace() }
        }
        if (count == 0L) return
        when (element.normalName()) {
            "body" -> bodyText = count
            "table" -> if (count > whiteTableText && hasWhitePaper(element)) whiteTableText = count
        }
        val parent = element.parent() ?: return
        children[parent] = (children[parent] ?: 0L) + count
    }

    private fun safeStylesheet(css: String): Boolean {
        if (!css.contains("background", true)) return true
        if (css.length > 64 * 1024 || css.contains('\\') || css.contains("/*")) return false
        var start = 0
        for (index in css.indices) {
            when (css[index]) {
                '{' -> start = index + 1
                '}' -> {
                    if (!safeDeclarations(css.substring(start, index))) return false
                    start = index + 1
                }
            }
        }
        return true
    }

    private fun safeDeclarations(css: String): Boolean {
        if (!css.contains("background", true)) return true
        if (css.contains('\\') || css.contains("/*")) return false
        if (hasIndependentInk(css)) return true
        return css.split(';').all { declaration ->
            val property = declaration.substringBefore(':').trim()
            if (!property.startsWith("background", true)) return@all true
            when (property.lowercase()) {
                "background", "background-color" -> {
                    val value = declaration.substringAfter(':').substringBefore('!').trim().lowercase()
                    value in WHITE || value == "transparent" || value == "none"
                }
                "background-image" -> declaration.substringAfter(':').trim().equals("none", true)
                "background-size", "background-position", "background-repeat", "background-attachment",
                "background-clip", "background-origin" -> true
                else -> false
            }
        }
    }

    private fun hasWhitePaper(table: Element): Boolean {
        if (table.hasAttr("background") || table.hasAttr("data-email-reader-ink") ||
            table.hasAttr("data-email-reader-white-paper") || table.hasAttr("data-email-reader-neutral")
        ) return false
        val style = table.attr("style")
        if (style.length > 2048 || !style.contains("background-color", ignoreCase = true)) return false
        var paper = false
        for (declaration in style.split(';')) {
            val property = declaration.substringBefore(':').trim().lowercase()
            if (property == "background-color") {
                if (paper || declaration.substringAfter(':').trim().lowercase() !in WHITE) return false
                paper = true
            } else if (property.startsWith("background") || property == "all" || property == "color") {
                return false
            }
        }
        return paper
    }

    // Inherited, system, variable and contextual colors still depend on the document default.
    private fun hasIndependentInk(declarations: String): Boolean {
        val colors = declarations.split(';').filter { it.substringBefore(':').trim().equals("color", true) }
        val value = colors.singleOrNull()?.substringAfter(':')?.trim()?.lowercase()?.removeSuffix("!important")?.trimEnd()
            ?: return false
        return hexInk.matches(value) || rgbInk.matches(value) || value in NAMED_INK
    }

    companion object {
        private val hexInk = Regex("""#(?:[0-9a-f]{3}|[0-9a-f]{6}|[0-9a-f]{6}ff)""")
        private val rgbInk = Regex("""rgb\(\s*[0-9]{1,3}\s*,\s*[0-9]{1,3}\s*,\s*[0-9]{1,3}\s*\)""")
        private val NAMED_INK = setOf("white", "black", "navy", "blue", "red", "green", "yellow", "gray", "grey")
        private val WHITE = setOf("white", "#fff", "#ffffff", "rgb(255,255,255)", "rgb(255, 255, 255)")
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

    private companion object {
        val rasterTypes = listOf("image/png", "image/jpeg", "image/gif", "image/webp", "image/avif")
    }
}
