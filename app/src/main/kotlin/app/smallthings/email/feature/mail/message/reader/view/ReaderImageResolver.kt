package app.smallthings.email.legacy.view

import android.content.Context
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/** Provides image streams to the owning message after it grants access. */
internal class ReaderImageResolver(
    private val store: () -> ReaderImageCache,
    cacheKey: () -> String?,
    private val calls: () -> Call.Factory,
) {
    constructor(context: Context, cacheKey: () -> String?) :
        this({ ReaderImageStore.from(context.applicationContext).cache }, cacheKey, { http })

    private val messageKey by lazy(cacheKey)
    private val generation = ReaderHtmlCache.shared.currentGeneration()

    @Volatile private var activated = false
    private val active get() = activated && generation == ReaderHtmlCache.shared.currentGeneration()
    private var retired = false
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

    fun openNativePicture(source: String): InputStream? {
        if (!active) return null
        val url = ReaderImageDocument.url(source) ?: return null
        cached(url)?.let { return it }
        if (!active) return null
        val call = calls().newCall(Request.Builder().url(url).header("Accept", "image/*").build())
        synchronized(this) {
            if (!active) return null
            outstanding.add(call)
        }
        var handedOff = false
        try {
            val response = call.execute()
            try {
                if (!active) return null
                if (response.code != 200 || response.headers["Set-Cookie"] != null ||
                    response.headers["Content-Security-Policy"] != null || response.headers["Cross-Origin-Resource-Policy"] != null) return null
                val body = response.body
                val mime = body.contentType()?.let { it.type + "/" + it.subtype } ?: return null
                val input = BufferedInputStream(body.byteStream())
                if (!ReaderRaster.matches(input, mime)) return null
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
                val result = guardedStream(stream, mime)
                handedOff = true
                return result
            } finally {
                if (!handedOff) response.close()
            }
        } catch (_: IOException) {
            return null
        } finally {
            if (!handedOff) synchronized(this) { outstanding.remove(call) }
        }
    }

    private fun cached(url: String): InputStream? {
        val key = messageKey ?: return null
        val image = store().read(key, url) ?: return null
        val input = BufferedInputStream(image.stream)
        return try {
            if (active && ReaderRaster.matches(input, image.mimeType) && active) guardedStream(input, image.mimeType)
            else { input.close(); null }
        } catch (_: IOException) {
            input.close()
            null
        }
    }

    // Carry the verified type to WebView. Re-probing would pull an entire second
    // buffer through the cache writer before the consumer reads its first byte.
    internal inner class VerifiedPicture(input: InputStream, val mime: String) : FilterInputStream(input) {
        private val closed = AtomicBoolean()

        private fun checkReadable() {
            if (!active || closed.get()) throw IOException("Reader retired")
        }

        override fun read(): Int {
            checkReadable()
            return super.read().also { checkReadable() }
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            checkReadable()
            return super.read(b, off, len).also { checkReadable() }
        }

        override fun skip(n: Long): Long {
            checkReadable()
            return super.skip(n).also { checkReadable() }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            synchronized(this@ReaderImageResolver) { openStreams.remove(this) }
            super.close()
        }
    }

    private fun guardedStream(input: InputStream, mime: String): InputStream? {
        val guarded = VerifiedPicture(input, mime)
        synchronized(this) {
            if (active) {
                openStreams.add(guarded)
                return guarded
            }
        }
        guarded.close()
        return null
    }

    companion object {
        private val http by lazy {
            OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .callTimeout(30, TimeUnit.SECONDS).build()
        }
    }
}

/** Only prefix admission. Decoding and authorization stay with the platform. */
internal object ReaderRaster {
    private const val PREFIX_BYTES = 16
    private const val MATCH_MASK = 31
    private val types = listOf("image/png", "image/jpeg", "image/gif", "image/webp", "image/avif")

    @JvmStatic private external fun signatureMaskV1(prefix: ByteArray, length: Int): Int

    fun matches(input: BufferedInputStream, mime: String): Boolean {
        val mask = probe(input) and MATCH_MASK
        val index = types.indexOf(mime)
        return index >= 0 && (mask and (1 shl index)) != 0
    }

    fun sniff(input: BufferedInputStream): String? {
        for (index in types.indices) {
            val receipt = probe(input)
            val mask = receipt and MATCH_MASK
            if ((receipt ushr 8) == PREFIX_BYTES) {
                // Reset guarantees the following probes would replay this full window.
                return types.getOrNull(Integer.numberOfTrailingZeros(mask and (-1 shl index)))
            }
            // An EOF-short probe can re-observe EOF/error on a reliable provider
            // pipe. Do not collapse these legacy probes into a single snapshot.
            if ((mask and (1 shl index)) != 0) return types[index]
        }
        return null
    }

    private fun probe(input: BufferedInputStream): Int {
        input.mark(PREFIX_BYTES)
        val prefix = ByteArray(PREFIX_BYTES)
        var used = 0
        while (used < prefix.size) {
            val count = input.read(prefix, used, prefix.size - used)
            if (count < 0) break
            if (count == 0) throw IOException("Image stream made no progress")
            used += count
        }
        input.reset()
        MailNativeLibrary.load()
        return (used shl 8) or signatureMaskV1(prefix, used)
    }
}
