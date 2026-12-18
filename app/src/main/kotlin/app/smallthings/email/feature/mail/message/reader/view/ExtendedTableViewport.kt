package app.smallthings.email.legacy.view

import android.content.Context
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ScrollView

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
