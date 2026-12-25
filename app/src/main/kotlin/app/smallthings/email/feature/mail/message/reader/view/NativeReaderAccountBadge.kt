package app.smallthings.email.legacy.view

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.View.OnClickListener
import android.widget.LinearLayout
import androidx.annotation.ColorInt
import androidx.appcompat.R as AppCompatR
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import app.smallthings.email.android.R
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.legacy.ui.NativeContactAvatarView
import app.smallthings.email.legacy.ui.base.toolbar.ToolbarHeadingInk
import app.smallthings.email.legacy.ui.base.toolbar.ToolbarHeadingSpace
import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeWindowBackdrop

/** An inert account label with the native group surface and the original account-color identity. */
class NativeReaderAccountBadge @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : NativeXmlTextView(context, attrs) {
    private val surface = NativeWindowBackdrop.foreground(Color.TRANSPARENT, darkWindow())
    private fun darkWindow() = NativeSurfaceMaterial.isDark(context, AppCompatR.attr.isLightTheme)
    private val clip = Path()

    @ColorInt private var accountColor = Color.TRANSPARENT

    init {
        isClickable = false
        isFocusable = false
        // Keep single-line transformation and end ellipsis, but lay RTL text out at the badge's width.
        setHorizontallyScrolling(false)
        surface.callback = this
    }

    fun setAccountColor(@ColorInt color: Int) {
        accountColor = color
        updateAccountPalette()
    }

    private fun updateAccountPalette() {
        // Account colors restored from existing settings can include alpha. Paint the same
        // opaque fill we use for contrast so the label never depends on an unknown underlay.
        val dark = darkWindow()
        val fill = if (Color.alpha(accountColor) == 255) {
            accountColor
        } else {
            ColorUtils.compositeColors(accountColor, NativeSurfaceMaterial.pageColor(context, dark))
        }
        surface.bind(fill, dark)
        setTextColor(NativeSurfaceMaterial.pageInk(fill, NativeSurfaceMaterial.foregroundGrainAlpha(dark), Color.WHITE).toInt())
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateBounds(w, h)
    }

    private fun updateBounds(w: Int, h: Int) {
        val radius = minOf(16f * resources.displayMetrics.density, minOf(w, h) * .5f)
        surface.setBounds(0, 0, w, h)
        clip.rewind()
        clip.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius, radius, Path.Direction.CW)
    }

    override fun invalidateDrawable(drawable: Drawable) {
        if (drawable === surface) invalidate() else super.invalidateDrawable(drawable)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateBounds(width, height)
        updateAccountPalette()
    }

    override fun onDraw(canvas: Canvas) {
        val save = canvas.save()
        // The chip fills the view's viewport while TextView scrolls its line within it.
        canvas.translate(scrollX.toFloat(), scrollY.toFloat())
        canvas.clipPath(clip)
        surface.draw(canvas)
        canvas.restoreToCount(save)
        super.onDraw(canvas)
    }
}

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

/** Sender presentation for the selected full-screen reader's existing navigation toolbar. */
internal class ReaderSenderHeading(context: Context, onDetails: OnClickListener) : LinearLayout(context), ToolbarHeadingInk, ToolbarHeadingSpace {
    override val preferredHeadingWidthDp: Int
        get() = maxOf(72, kotlin.math.ceil(largeMailboxWidth() / resources.displayMetrics.density).toInt())
    override val collapsibleActionId get() = R.id.delete
    private var showAvatar = false
    val avatar = NativeContactAvatarView(context).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    val sender = NativeRichTextView(context).apply {
        includeFontPadding = false
        setTextColor(context.nativeSemanticPalette().onSurface)
        textAlignment = TEXT_ALIGNMENT_VIEW_START
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    val address = NativeRichTextView(context).apply {
        includeFontPadding = false
        setTextColor(context.nativeSemanticPalette().onSurface)
        textAlignment = TEXT_ALIGNMENT_VIEW_START
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.MIDDLE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = GONE
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        setPaddingRelative(dp(2), 0, dp(4), 0)
        addView(avatar, LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(6) })
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(sender, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(address, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        setOnClickListener(onDetails)
        isFocusable = true
        ViewCompat.setAccessibilityHeading(this, true)
        bindAppearance()
    }

    fun showAvatar(value: Boolean) {
        if (showAvatar == value) return
        showAvatar = value
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val avatarParams = avatar.layoutParams as LayoutParams
        val widthWithAvatar = paddingStart + avatarParams.width + avatarParams.marginEnd +
            maxOf(dp(48), largeMailboxWidth()) + paddingEnd
        val hasRoom = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED ||
            MeasureSpec.getSize(widthMeasureSpec) >= widthWithAvatar
        avatar.visibility = if (showAvatar && hasRoom) VISIBLE else GONE
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun largeMailboxWidth(): Int =
        if (address.visibility == VISIBLE && resources.configuration.fontScale >= 1.5f) {
            kotlin.math.ceil(address.paint.measureText(address.text.toString())).toInt()
        } else 0

    override fun setToolbarHeadingInk(color: Int) {
        if (sender.currentTextColor != color) sender.setTextColor(color)
        if (address.currentTextColor != color) address.setTextColor(color)
    }

    fun bindSender(value: CharSequence, subtitle: CharSequence = "") {
        sender.text = value
        address.text = subtitle
        address.visibility = GONE
        contentDescription = if (subtitle.isEmpty()) value else "$value, $subtitle"
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindAppearance()
    }

    private fun bindAppearance() {
        sender.bindHeaderTypography(MailParagraphRole.TITLE_MEDIUM)
        address.bindHeaderTypography(MailParagraphRole.BODY_SMALL)
        foreground = context.readerActionBackground(context.nativeSemanticPalette().primary)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
