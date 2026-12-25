package app.smallthings.email.legacy.view

import android.app.Application
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ClickableSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.widget.TextViewCompat
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.html.cleaner.RenderedMessageCache
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettingsPreferenceManager
import app.smallthings.email.core.preference.network.NetworkSettingsPreferenceManager
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.metrics
import app.smallthings.email.core.ui.theme.api.ThemeManager
import app.smallthings.email.legacy.FontSizes
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.getKoin
import org.smallthingz.ui.NativeReaderPalette

internal fun TextView.bindHeaderTypography(role: MailParagraphRole, customSp: Int = FontSizes.FONT_DEFAULT) {
    val metrics = role.metrics(context, customSp)
    setTextSize(TypedValue.COMPLEX_UNIT_PX, metrics.fontSizePx)
    typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(typeface, role.weight, false)
        else Typeface.create(typeface, if (role.weight >= 600) Typeface.BOLD else Typeface.NORMAL)
    letterSpacing = metrics.letterSpacingEm
    TextViewCompat.setLineHeight(this, metrics.lineHeightPx.roundToInt())
}

internal fun Context.readerActionBackground(accent: Int, radiusDp: Int = 12): RippleDrawable {
    val density = resources.displayMetrics.density
    fun shape(fill: Int, focused: Boolean = false) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = (radiusDp * density).roundToInt().toFloat()
        if (focused) setStroke((2 * density).roundToInt().coerceAtLeast(1), accent)
    }
    val states = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_enabled, android.R.attr.state_focused), shape(Color.TRANSPARENT, true))
        addState(intArrayOf(), shape(Color.TRANSPARENT))
    }
    return RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 40)), states, shape(Color.WHITE))
}

/** Keep Chromium's actual surface at the reader viewport size. The outer reader still owns the
 * real scroll extent, including the header above the document and attachments below it. */
internal class ExtendedTableViewport(
    context: Context,
    private val browser: ExtendedMessageView,
) : FrameLayout(context) {
    private var reader: ScrollView? = null
    private var updating = false
    private var extent = 0
    private val readerLocation = IntArray(2)
    private val documentLocation = IntArray(2)
    private val onScroll = ViewTreeObserver.OnScrollChangedListener { followReader() }
    private val beforeDraw = ViewTreeObserver.OnPreDrawListener {
        if (browser.measuredHeight != viewportHeight() || documentExtent() != extent) requestLayout()
        followReader()
        true
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        browser.overScrollMode = OVER_SCROLL_NEVER
        addView(browser, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        reader = generateSequence(parent) { it.parent }.filterIsInstance<NonLockingScrollView>().firstOrNull()
        viewTreeObserver.addOnScrollChangedListener(onScroll)
        viewTreeObserver.addOnPreDrawListener(beforeDraw)
    }

    override fun onDetachedFromWindow() {
        if (viewTreeObserver.isAlive) {
            viewTreeObserver.removeOnScrollChangedListener(onScroll)
            viewTreeObserver.removeOnPreDrawListener(beforeDraw)
        }
        reader = null
        super.onDetachedFromWindow()
    }

    private fun viewportHeight(): Int {
        val outer = reader
        val available = if (outer == null) 0 else outer.height - outer.paddingTop - outer.paddingBottom
        if (outer == null || available <= 0) return rootView.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        if (!isLaidOut || extent == 0) return available
        // Chromium's focus and accessibility logic must see only the part of the body
        // exposed between the header and attachments.
        val top = outer.scrollY - documentTop(outer)
        val visible = minOf(extent.toLong(), top.toLong() + available) - maxOf(0, top)
        return if (visible > 0) visible.toInt() else browser.measuredHeight.coerceIn(1, available)
    }

    private fun documentExtent() = maxOf(browser.measuredHeight, browser.documentHeightPx())

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(viewportHeight().coerceAtLeast(1), MeasureSpec.EXACTLY))
        extent = documentExtent()
        setMeasuredDimension(measuredWidthAndState, resolveSizeAndState(extent, heightMeasureSpec, 0))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        // FrameLayout normally expands match-parent children to its full size. The layout slot is
        // deliberately the content height, while this single real child occupies just one viewport.
        browser.layout(0, 0, measuredWidth, browser.measuredHeight)
        followReader()
    }

    private fun documentTop(outer: ScrollView): Int {
        outer.getLocationInWindow(readerLocation)
        getLocationInWindow(documentLocation)
        return documentLocation[1] - readerLocation[1] + outer.scrollY - outer.paddingTop
    }

    private fun followReader() {
        val outer = reader ?: return
        if (updating || browser.height == 0) return
        val offset = (outer.scrollY - documentTop(outer)).coerceIn(0, (height - browser.height).coerceAtLeast(0))
        updating = true
        try {
            if (browser.translationY != offset.toFloat()) browser.translationY = offset.toFloat()
            if (browser.scrollY != offset) browser.scrollTo(browser.scrollX, offset)
        } finally {
            updating = false
        }
    }

    /** WebView also scrolls in response to a real keyboard, accessibility or focused-link request. */
    fun browserScrolled(y: Int, previous: Int) {
        val outer = reader ?: return
        if (updating || y == previous || !isLaidOut || !browser.isLaidOut) return
        val limit = (height - browser.height).coerceAtLeast(0)
        // Keyboard and accessibility can request an absolute DOM position while the header is
        // still onscreen. Use the inverse of followReader instead of adding a viewport delta.
        val desired = if (y <= 0) 0 else documentTop(outer) + y.coerceAtMost(limit)
        updating = true
        try {
            outer.scrollTo(outer.scrollX, desired)
        } finally {
            updating = false
        }
        followReader()
    }
}

/** Display defaults for app-generated content and the transparent message reader canvas. */
internal object NativeMessageHtmlTheme {
    val originalReaderCanvas = MessageHtmlThemeSlot.originalCanvas()
    val originalGeneratedCss = MessageHtmlThemeSlot.originalGenerated()

    fun css(colors: NativeReaderPalette, quoteBorderVariable: String, readerDarkTheme: Boolean? = null): String =
        MessageHtmlThemeSlot.paletteSheet(readerDarkTheme != null, readerDarkTheme == true, colors.background,
            if (readerDarkTheme != null) colors.onSurface else colors.onBackground, colors.outlineVariant,
            colors.onSurfaceVariant, colors.primary, colors.tertiary, quoteBorderVariable).trimIndent()

    private class Canvas(val colors: NativeReaderPalette, val css: String)

    @Volatile private var standardCanvas: Canvas? = null
    @Volatile private var darkAuthoredCanvas: Canvas? = null

    /** The transparent reader canvas lets the actual native backdrop draw its surface and grain. */
    fun readerCanvas(colors: NativeReaderPalette, darkAuthoredDocument: Boolean = false): String {
        val cached = if (darkAuthoredDocument) darkAuthoredCanvas else standardCanvas
        if (cached != null && cached.colors == colors) return cached.css
        val page = if (darkAuthoredDocument && colors.background ushr 24 == 255) colors.pageInk() else 0L
        val css = MessageHtmlThemeSlot.canvasSheet(darkAuthoredDocument, colors.background, colors.onSurface,
            colors.primary, page.toInt(), accentShare(colors, (page ushr 32).toInt()))
        val entry = Canvas(colors, css)
        if (darkAuthoredDocument) darkAuthoredCanvas = entry else standardCanvas = entry
        return css
    }

    private fun accentShare(colors: NativeReaderPalette, page: Int): Int {
        if (page == 0 || colors.onSurface ushr 24 != 0xff) return 0
        // Black is the darkest possible author ink in an opaque sRGB mix. Checking this
        // lower bound covers every approved accent without reading message data on the UI thread.
        val backgroundLuminance = ColorUtils.calculateLuminance(page)
        for (share in 60 downTo 20 step 20) {
            val floor = ColorUtils.blendARGB(colors.onSurface, 0xff000000.toInt(), share / 100f)
            val floorLuminance = ColorUtils.calculateLuminance(floor)
            if ((floorLuminance + 0.05) / (backgroundLuminance + 0.05) >= 4.7) return share
        }
        return 0
    }
}

/** One immutable source and window palette, resolved on a reader worker. */
internal class NativeReaderProjection(
    val source: String,
    val colors: NativeReaderPalette,
    val dark: Boolean,
    private val quoteVariable: String,
    val originalColors: Boolean = false,
) {
    companion object {
        fun capture(context: Context, source: String, colors: NativeReaderPalette, dark: Boolean, original: Boolean): NativeReaderProjection {
            val quote = "--${context.packageName.replace('.', '-')}__blockquote-default-border-color"
            return NativeReaderProjection(source, colors, dark, quote, original)
        }
    }

    // Independent of full layout. A press and a subsequent swipe can share
    // this bounded text without waiting for the selected HTML projection.
    internal val passiveText: String by lazy { ReadableMessage.preview(source) }

    private var resolved: String? = null
    private var aheadOwner: ReaderHtmlCache.ProjectionOwner? = null
    private var aheadEligible: (() -> Boolean)? = null
    private var aheadStored = false
    internal var canonicalAddress: app.smallthings.email.compat.html.cleaner.ProjectionRecord.Address? = null

    /** Worker-only. Source is a verified, complete, local authored root under the same bound as selection. */
    @Synchronized internal fun preparePersistent(owner: ReaderHtmlCache.ProjectionOwner, eligible: () -> Boolean): Boolean {
        if (!eligible() || source.length !in ReaderHtmlCache.SELECTED_PROJECTION_MIN..ReaderHtmlCache.SELECTED_PROJECTION_MAX) return false
        aheadOwner = owner
        aheadEligible = eligible
        try { layoutSource(); return aheadStored } finally { aheadOwner = null; aheadEligible = null }
    }
    internal var selectedOwner: ReaderHtmlCache.ProjectionOwner? = null
    // Volatile publication lets an attached, owned UI pane remember without waiting on a worker.
    private class Completed(val owner: ReaderHtmlCache.ProjectionOwner, val key: ReaderHtmlCache.ProjectionStyle,
        val result: ReaderHtmlCache.ProjectionResult)
    @Volatile private var completed: Completed? = null

    internal fun rememberSelected(owner: ReaderHtmlCache.ProjectionOwner) {
        val value = completed ?: return
        if (value.owner != owner) return
        ReaderHtmlCache.shared.rememberSelectedResult(owner, value.key, source, value.result)
    }

    @Synchronized fun layoutSource(): String {
        resolved?.let { return it }
        val generated = MessageHtmlThemeSlot.isGeneratedReaderDocument(source)
        val canvas = if (originalColors) NativeMessageHtmlTheme.originalReaderCanvas else {
            val surface = if (!generated && colors.background ushr 24 == 255) {
                "/*mail-reader-surface:" + (colors.background and 0xffffff).toString(16).padStart(6, '0') + "*/"
            } else ""
            surface + NativeMessageHtmlTheme.readerCanvas(colors, dark && !generated)
        }
        val owner = (selectedOwner ?: aheadOwner)?.takeUnless { generated }
        val style = owner?.let { ReaderHtmlCache.ProjectionStyle(dark, originalColors, colors.background,
            colors.onSurface, colors.onSurfaceVariant, colors.primary, quoteVariable, canvas) }
        var diskTicket: RenderedMessageCache.Ticket? = null
        if (owner != null && style != null) {
            val memory = selectedOwner?.let { ReaderHtmlCache.shared.selectedResult(it, style, source) }
            if (memory == null && (aheadOwner != null || ReaderHtmlCache.shared.ownsSelectedSource(owner, source))) {
                diskTicket = RenderedMessageCache.ticket(owner, style, source)
            }
            val cached = memory ?: diskTicket?.let(RenderedMessageCache::read)
            cached?.let {
                RenderedMessageCache.observeForQa?.invoke(when {
                    memory != null -> "memory-hit"
                    aheadOwner != null -> "ahead-hit"
                    else -> "disk-hit"
                })
                aheadStored = true
                resolved = cached.html
                completed = Completed(owner, style, cached)
                return cached.html
            }
        }
        val authored = if (generated) source else {
            AuthoredNewsletterTheme.project(
                source, dark, colors.background, colors.onSurface, colors.onSurfaceVariant, colors.primary, originalColors,
            )
        }
        return MessageHtmlThemeSlot.projectReader(authored, canvas) {
            if (originalColors) NativeMessageHtmlTheme.originalGeneratedCss else NativeMessageHtmlTheme.css(colors, quoteVariable, dark)
        }.also { html ->
            resolved = html
            if (owner != null && style != null && html.length <= ReaderHtmlCache.SELECTED_PROJECTION_OUTPUT_MAX) {
                val result = ReaderHtmlCache.ProjectionResult(html, false /* reserved legacy table flag */)
                completed = Completed(owner, style, result)
                diskTicket?.let { ticket ->
                    val eligible = aheadEligible
                    if (eligible == null) RenderedMessageCache.offer(ticket, result)
                    else aheadStored = RenderedMessageCache.storeAhead(ticket, result, canonicalAddress, source, eligible)
                }
            }
        }
    }
}

/** Rust owns visible text and link ranges. Only the platform typesetting and
 * the selected reader's gesture-gated activation callback belong here. */
internal class ReadableMessage private constructor(
    private val checkActive: () -> Unit,
    private val onLink: (String) -> Unit,
) {
    internal class Link(val address: String, private val activate: (String) -> Unit) : ClickableSpan() {
        override fun onClick(widget: View) = activate(address)
    }

    private val text = SpannableStringBuilder()
    private external fun render(source: String)
    private external fun flow(source: String, generated: Boolean): Boolean

    @Suppress("unused") // Called synchronously by the MailCraft block adapter.
    private fun appendRun(value: String, flags: Int, target: String?) {
        checkActive()
        if (value.isEmpty()) return
        val start = text.length
        text.append(value)
        fun applySpan(span: Any) = text.setSpan(span, start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val face = flags and (Typeface.BOLD or Typeface.ITALIC)
        if (face != Typeface.NORMAL) applySpan(StyleSpan(face))
        if (flags and 4 != 0) applySpan(UnderlineSpan())
        if (flags and 8 != 0) applySpan(StrikethroughSpan())
        if (flags and 16 != 0) applySpan(TypefaceSpan("monospace"))
        if (flags and 32 != 0) applySpan(RelativeSizeSpan(1.45f))
        if (flags and 64 != 0) applySpan(RelativeSizeSpan(1.2f))
        if (target != null) publish(target, start, text.length)
    }

    @Suppress("unused") // Called synchronously during render, never retained by Rust.
    private fun publish(value: String?, start: Int, end: Int) {
        checkActive()
        if (value == null) return
        if (start < 0) {
            text.append(value)
        } else {
            text.setSpan(Link(value, onLink), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    companion object {
        @JvmStatic private external fun previewV1(source: String): String

        fun preview(source: String): String {
            MailNativeLibrary.load()
            return previewV1(source)
        }

        fun formatted(source: String, generated: Boolean, checkActive: () -> Unit, onLink: (String) -> Unit): CharSequence? {
            checkActive()
            MailNativeLibrary.load()
            val scene = ReadableMessage(checkActive, onLink)
            return if (scene.flow(source, generated) && scene.text.isNotBlank()) scene.text else null
        }

        fun prepare(source: String, checkActive: () -> Unit, onLink: (String) -> Unit): CharSequence {
            checkActive()
            MailNativeLibrary.load()
            val scene = ReadableMessage(checkActive, onLink)
            scene.render(source)
            return scene.text
        }
    }
}

internal class ReaderImageStore(context: Context, private val settings: () -> NetworkSettingsPreferenceManager) {
    private val app = context.applicationContext
    private val directory by lazy { cacheDirectory(app) }
    private val io = CoroutineScope(Dispatchers.IO)
    private val cacheRevision = MutableStateFlow(0L)
    val cacheRevisions = cacheRevision.asStateFlow()
    private val backend by lazy {
        ReaderImageCache(directory, settings().getConfig().remoteImageCacheSizeMiB * MIB) {
            cacheRevision.update { it + 1 }
        }
    }
    private val observer by lazy {
        io.launch {
            settings().getConfigFlow().map { it.remoteImageCacheSizeMiB }.distinctUntilChanged().collect { limit ->
                try {
                    backend.resize(limit * MIB)
                    cacheRevision.update { it + 1 }
                } catch (_: IOException) {
                    // The next cache operation can retry after a storage failure.
                }
            }
        }
    }
    val cache: ReaderImageCache
        get() {
            observer
            return backend
        }

    init {
        io.launch { if (directory.isDirectory) observer }
    }

    suspend fun pageEntries(afterKey: String?, limit: Int): List<ReaderImageCache.StoredEntry> =
        withContext(Dispatchers.IO) { backend.pageEntries(afterKey, limit) }

    suspend fun removeEntry(id: String): Boolean = withContext(Dispatchers.IO) {
        cache.removeEntry(id).also { removed -> if (removed) cacheRevision.update { it + 1 } }
    }

    fun mayHaveEntries() = directory.isDirectory && cache.mayHaveEntries()

    fun contains(messageKey: String, url: String) = cache.contains(messageKey, url)

    companion object {
        private const val MIB = 1024L * 1024
        fun cacheDirectory(context: Context): File = cacheDirectory(context.cacheDir)
        fun cacheDirectory(cacheDir: File): File = File(cacheDir, "reader-images-v1")
        fun from(context: Context): ReaderImageStore = (context.applicationContext as Application).getKoin().get()
    }
}

class WebViewConfigProvider(
    private val themeManager: ThemeManager,
    private val visualSettings: DisplayVisualSettingsPreferenceManager,
) {
    fun current(): WebViewConfig {
        return WebViewConfig(
            useDarkMode = themeManager.isDarkTheme,
            autoFitWidth = visualSettings.getConfig().isAutoFitWidth,
            textZoom = LegacyMail.fontSizes.messageViewContentAsPercent,
        )
    }
}
