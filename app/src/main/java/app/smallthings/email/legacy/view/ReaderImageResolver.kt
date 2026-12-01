package app.smallthings.email.legacy.view

import android.content.Context
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/** One selected document. Passive and disposed WebViews never delegate into this resolver. */
internal class ReaderImageResolver private constructor(
    private val store: () -> ReaderImageCache,
    private val document: ReaderImageDocument?,
    cacheKey: () -> String?,
    private val allowNetwork: Boolean,
    private val onAliasMiss: () -> Unit,
    private val calls: () -> Call.Factory,
) {
    constructor(store: () -> ReaderImageCache, document: ReaderImageDocument, allowNetwork: Boolean,
        onAliasMiss: () -> Unit = {}, calls: () -> Call.Factory) :
        this(store, document, { document.messageKey }, allowNetwork, onAliasMiss, calls)

    /** Called only for img sources delivered by the native view after message consent. */
    constructor(context: Context, cacheKey: () -> String?) :
        this({ ReaderImageStore.from(context.applicationContext).cache }, null, cacheKey, true, {}, { http })

    private val messageKey by lazy(cacheKey)
    private val generation = document?.generation ?: ReaderHtmlCache.shared.currentGeneration()

    constructor(context: Context, document: ReaderImageDocument, allowNetwork: Boolean, onAliasMiss: () -> Unit = {}) :
        this({ ReaderImageStore.from(context.applicationContext).cache }, document, allowNetwork, onAliasMiss, { http })

    @Volatile private var activated = false
    private val active get() = activated && generation == ReaderHtmlCache.shared.currentGeneration()
    private var retired = false
    private val reportedMiss = java.util.concurrent.atomic.AtomicBoolean()
    private val outstanding = mutableSetOf<Call>()

    private val openStreams = mutableSetOf<InputStream>()

    @Synchronized fun activate() { if (!retired) activated = true }

    @Synchronized fun retire() {
        activated = false
        retired = true
        outstanding.forEach { it.cancel() }
        outstanding.clear()
        val streams = openStreams.toList()
        openStreams.clear()
        if (streams.isNotEmpty()) CoroutineScope(Dispatchers.IO).launch {
            streams.forEach { try { it.close() } catch (_: IOException) { } }
        }
    }

    fun intercept(request: WebResourceRequest): WebResourceResponse? {
        val document = document ?: return denied()
        val uri = request.url
        if (uri.scheme == "cid") {
            val url = document.cachedAliases[uri.schemeSpecificPart] ?: return null
            if (request.isForMainFrame) return denied()
            if (!active) {
                reportAliasMiss()
                return denied()
            }
            cached(url)?.let { return it }
            reportAliasMiss()
            return denied()
        }
        if (uri.scheme != "https" && uri.scheme != "http") return null
        if (!active || !allowNetwork) return denied()
        if (request.isForMainFrame || request.method != "GET" || request.isRedirect) return null
        val url = ReaderImageDocument.url(uri.toString()) ?: return null
        if (url !in document.imageUrls) return null
        val headers = request.requestHeaders
        val dest = headers.entries.firstOrNull { it.key.equals("Sec-Fetch-Dest", true) }?.value
        val accept = headers.entries.firstOrNull { it.key.equals("Accept", true) }?.value.orEmpty()
        if (dest != "image" && (dest != null || !accept.startsWith("image/", ignoreCase = true))) return null
        if (headers.keys.any { header -> PRIVATE_HEADERS.any { it.equals(header, true) } }) return null
        return remoteImage(url)
    }

    fun openNativePicture(source: String): InputStream? {
        if (document != null || !active) return null
        val url = ReaderImageDocument.url(source) ?: return null
        return remoteImage(url)?.data
    }

    private fun remoteImage(url: String): WebResourceResponse? {
        cached(url)?.let { return it }
        if (!active) return denied()
        val call = calls().newCall(Request.Builder().url(url).header("Accept", "image/*").build())
        synchronized(this) {
            if (!active) return denied()
            outstanding.add(call)
        }
        var handedOff = false
        try {
            val response = call.execute()
            try {
                if (!active) return denied()
                // Chromium retains its original redirect, auth and response policy behavior.
                if (response.code != 200 || response.headers["Set-Cookie"] != null ||
                    response.headers["Content-Security-Policy"] != null || response.headers["Cross-Origin-Resource-Policy"] != null) return null
                val body = response.body
                val mime = body.contentType()?.let { it.type + "/" + it.subtype } ?: return null
                val input = BufferedInputStream(body.byteStream())
                if (!isRaster(input, mime)) return null
                val length = body.contentLength().takeIf { it >= 0 }
                val writer = if (response.cacheControl.noStore) null else messageKey?.let { store().writer(it, url, mime, length) }
                val stream = object : InputStream() {
                    private var staging = writer
                    private var delivered = 0L
                    private val single = ByteArray(1)
                    override fun read(): Int = if (read(single, 0, 1) == -1) -1 else single[0].toInt() and 255
                    override fun read(buffer: ByteArray, offset: Int, size: Int): Int {
                        try {
                            if (!active) throw IOException("Reader retired")
                            val count = input.read(buffer, offset, size)
                            if (count > 0) {
                                delivered += count
                                if (staging?.append(buffer, offset, count) == false) staging = null
                            }
                            if (count == -1 || length != null && length == delivered) {
                                staging?.finish { active }
                                staging = null
                            }
                            return count
                        } catch (e: IOException) {
                            close()
                            throw e
                        }
                    }

                    override fun close() {
                        try { staging?.close(); input.close() } finally {
                            response.close()
                            synchronized(this@ReaderImageResolver) { outstanding.remove(call) }
                        }
                    }
                }
                val result = content(mime, stream)
                handedOff = true
                return result
            } finally {
                if (!handedOff) response.close()
            }
        } catch (_: IOException) {
            return if (active) null else denied()
        } finally {
            if (!handedOff) synchronized(this) { outstanding.remove(call) }
        }
    }

    private fun reportAliasMiss() {
        if (!allowNetwork && activated && reportedMiss.compareAndSet(false, true)) onAliasMiss()
    }

    private fun cached(url: String): WebResourceResponse? {
        val key = messageKey ?: return null
        val image = store().read(key, url, ::reportAliasMiss) ?: return null
        val input = BufferedInputStream(image.stream)
        return try {
            if (active && isRaster(input, image.mimeType) && active) content(image.mimeType, input)
            else { input.close(); null }
        } catch (_: IOException) {
            input.close()
            null
        }
    }

    private fun content(type: String, input: InputStream): WebResourceResponse {
        val guarded = object : FilterInputStream(input) {
            override fun read(): Int = if (active) super.read() else throw IOException("Reader retired")
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                if (active) super.read(b, off, len) else throw IOException("Reader retired")
            override fun close() {
                synchronized(this@ReaderImageResolver) { openStreams.remove(this) }
                super.close()
            }
        }
        synchronized(this) {
            if (active) openStreams.add(guarded) else {
                guarded.close()
                return denied()
            }
        }
        return WebResourceResponse(type, null, guarded).apply {
            responseHeaders = mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff")
        }
    }

    private fun denied() = WebResourceResponse(null, null, null)

    companion object {
        private val PRIVATE_HEADERS = setOf("Cookie", "Authorization", "Proxy-Authorization", "Range", "Origin")
        private val http by lazy {
            OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .callTimeout(30, TimeUnit.SECONDS).build()
        }
        internal fun isRaster(input: BufferedInputStream, mime: String): Boolean {
            input.mark(16)
            val prefix = ByteArray(16)
            var used = 0
            while (used < prefix.size) {
                val n = input.read(prefix, used, prefix.size - used)
                if (n < 0) break
                used += n
            }
            input.reset()
            fun text(offset: Int, value: String) =
                used >= offset + value.length && value.indices.all { prefix[offset + it].toInt() == value[it].code }
            return when (mime) {
                "image/png" -> used >= 8 && prefix.copyOfRange(0, 8).contentEquals(byteArrayOf(-119,80,78,71,13,10,26,10))
                "image/jpeg" -> used >= 3 && prefix[0] == (-1).toByte() && prefix[1] == (-40).toByte() && prefix[2] == (-1).toByte()
                "image/gif" -> text(0, "GIF87a") || text(0, "GIF89a")
                "image/webp" -> text(0, "RIFF") && text(8, "WEBP")
                "image/avif" -> text(4, "ftyp") && (text(8, "avif") || text(8, "avis"))
                else -> false
            }
        }
    }
}
