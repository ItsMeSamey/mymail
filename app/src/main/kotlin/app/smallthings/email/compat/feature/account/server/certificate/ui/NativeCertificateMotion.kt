package app.smallthings.email.compat.feature.account.server.certificate.ui

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import app.smallthings.email.compat.feature.account.common.ui.AccountContentSize
import app.smallthings.email.compat.feature.account.common.ui.AccountFrameClock
import app.smallthings.email.compat.feature.account.common.ui.AccountFrames
import app.smallthings.email.compat.feature.account.common.ui.AccountStatusMotion.Scalar
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private val emptySize = AccountContentSize(0, 0)

private class CertificateSize {
    private val width = Scalar(0f)
    private val height = Scalar(0f)
    val value get() = AccountContentSize(width.value.roundToInt(), height.value.roundToInt())
    val running get() = width.running || height.running
    fun target(size: AccountContentSize, time: Long) {
        width.target(size.width.toFloat(), time)
        height.target(size.height.toFloat(), time)
    }
    fun snap(size: AccountContentSize) {
        width.snap(size.width.toFloat())
        height.snap(size.height.toFloat())
    }
    fun frame(time: Long) {
        width.frame(time, false)
        height.frame(time, false)
    }
}

internal abstract class CertificateMotionLayout(
    context: Context,
    clock: AccountFrameClock,
) : ViewGroup(context), AutoCloseable {
    private var ready = false
    private var closed = false
    private var startFrame: Long? = null
    protected var playTime = 0L
        private set
    protected var snapNextMeasure = true
    protected abstract val running: Boolean
    protected abstract fun sample(frameTime: Long, playTime: Long, durationScale: Float)
    protected abstract fun snapPresentation()
    private val frames = AccountFrames(clock, { !closed && present && running }) { time, scale ->
        if (scale <= 0f || !present) {
            settle()
        } else {
            val origin = startFrame ?: time.also { startFrame = it }
            playTime = ((time - origin).coerceAtLeast(0L).toDouble() / scale.toDouble()).roundToLong()
            sample(time, playTime, scale)
            requestLayout()
            invalidate()
            if (!running) { startFrame = null; playTime = 0L }
        }
    }
    protected val durationScale get() = frames.durationScale.coerceAtLeast(0f)
    protected val present get() = isAttachedToWindow && isShown && windowVisibility == VISIBLE
    protected val canAnimate get() = !closed && present && isLaidOut && durationScale > 0f

    init {
        clipChildren = true
        clipToPadding = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        ready = true
    }

    protected fun requestFrames() {
        if (closed || !present || durationScale == 0f) {
            if (ready && running) settle()
            return
        }
        frames.request()
    }

    protected fun settle() {
        frames.cancel()
        startFrame = null
        playTime = 0L
        snapNextMeasure = true
        snapPresentation()
        requestLayout()
        invalidate()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); settle() }
    override fun onDetachedFromWindow() { settle(); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (ready && (visibility != VISIBLE || !isShown)) settle()
    }
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (ready && visibility != VISIBLE) settle()
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        settle()
    }
    override fun onRtlPropertiesChanged(layoutDirection: Int) {
        super.onRtlPropertiesChanged(layoutDirection)
        if (ready) requestLayout()
    }

    protected fun childWidth(spec: Int): Int = MeasureSpec.makeMeasureSpec(
        MeasureSpec.getSize(spec),
        if (MeasureSpec.getMode(spec) == MeasureSpec.UNSPECIFIED) MeasureSpec.UNSPECIFIED else MeasureSpec.EXACTLY,
    )
    protected fun layoutStart(child: View, top: Int = 0) {
        val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - child.measuredWidth else 0
        child.layout(x, top, x + child.measuredWidth, top + child.measuredHeight)
    }

    override fun close() {
        if (closed) return
        closed = true
        settle()
    }
}

/** AnimatedContent(false -> empty, true -> retained details), with its default SizeTransform. */
internal class CertificateDetailsMotion(
    context: Context,
    clock: AccountFrameClock,
    private val content: View,
) : CertificateMotionLayout(context, clock) {
    var targetVisible = false
        private set
    private val opacity = Scalar(0f)
    private val scale = Scalar(.92f)
    private val size = CertificateSize()
    private val contentImportance = content.importantForAccessibility
    private var transitioning = false
    private var natural = emptySize
    override val running get() = opacity.running || scale.running || size.running

    init {
        addView(content)
        content.visibility = GONE
    }

    fun bind(visible: Boolean) {
        if (targetVisible == visible) return
        targetVisible = visible
        // Retired certificate text may still paint, but is no longer a semantic target.
        content.importantForAccessibility = if (visible) contentImportance
            else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (!canAnimate) {
            settle()
            return
        }
        val wasAbsent = content.visibility == GONE
        content.visibility = VISIBLE
        if (visible && wasAbsent) {
            opacity.snap(0f)
            scale.snap(.92f)
        }
        opacity.target(if (visible) 1f else 0f, playTime, duration = if (visible) 220 else 90, delay = if (visible) 90 else 0)
        scale.target(1f, playTime, duration = if (visible) 220 else 0, delay = if (visible) 90 else 0)
        transitioning = true
        publish()
        requestLayout()
        requestFrames()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        content.measure(childWidth(widthMeasureSpec), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        natural = AccountContentSize(content.measuredWidth, content.measuredHeight)
        val target = if (targetVisible) natural else emptySize
        if (snapNextMeasure || !present || durationScale == 0f) {
            size.snap(target)
            snapNextMeasure = false
        } else if (transitioning) {
            size.target(target, playTime)
        } else {
            size.snap(target)
        }
        setMeasuredDimension(resolveSize(size.value.width.coerceAtLeast(0), widthMeasureSpec),
            resolveSize(size.value.height.coerceAtLeast(0), heightMeasureSpec))
        finishIfIdle()
        requestFrames()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        layoutStart(content)
        content.pivotX = content.measuredWidth * .5f
        content.pivotY = content.measuredHeight * .5f
        publish()
    }

    override fun sample(frameTime: Long, playTime: Long, durationScale: Float) {
        opacity.frame(playTime, false)
        scale.frame(playTime, false)
        size.frame(playTime)
        finishIfIdle()
        publish()
    }

    private fun finishIfIdle() {
        if (!running) {
            transitioning = false
            if (!targetVisible) content.visibility = GONE
        }
    }

    private fun publish() {
        content.alpha = opacity.value.coerceIn(0f, 1f)
        content.scaleX = scale.value
        content.scaleY = scale.value
    }

    override fun snapPresentation() {
        opacity.snap(if (targetVisible) 1f else 0f)
        scale.snap(if (targetVisible) 1f else .92f)
        size.snap(if (targetVisible) natural else emptySize)
        transitioning = false
        content.visibility = if (targetVisible) VISIBLE else GONE
        content.importantForAccessibility = if (targetVisible) contentImportance
            else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        publish()
    }
}

/** Crossfade occupies the maximum retained action size; the enclosing column animates its size. */
internal class CertificateActionsMotion(
    context: Context,
    clock: AccountFrameClock,
    private val back: View,
    private val advanced: View,
    private val accept: View,
) : CertificateMotionLayout(context, clock) {
    var accepting = false
        private set
    private val advancedImportance = advanced.importantForAccessibility
    private val acceptImportance = accept.importantForAccessibility
    private val advancedOpacity = Scalar(1f)
    private val acceptOpacity = Scalar(0f)
    private val size = CertificateSize()
    private var natural = emptySize
    override val running get() = advancedOpacity.running || acceptOpacity.running || size.running

    init {
        addView(back)
        addView(advanced)
        addView(accept)
        accept.visibility = GONE
    }

    /** Returns true only for a new authoritative target; the caller revokes any retained presses. */
    fun bind(showAccept: Boolean): Boolean {
        if (accepting == showAccept) return false
        accepting = showAccept
        advanced.importantForAccessibility = if (accepting) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            else advancedImportance
        accept.importantForAccessibility = if (accepting) acceptImportance
            else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (!canAnimate) {
            settle()
            return true
        }
        advanced.visibility = VISIBLE
        accept.visibility = VISIBLE
        bringChildToFront(if (accepting) accept else advanced)
        advancedOpacity.target(if (accepting) 0f else 1f, playTime, duration = 300)
        acceptOpacity.target(if (accepting) 1f else 0f, playTime, duration = 300)
        publish()
        requestLayout()
        requestFrames()
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = childWidth(widthMeasureSpec)
        val h = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        back.measure(w, h)
        if (advanced.visibility != GONE) advanced.measure(w, h)
        if (accept.visibility != GONE) accept.measure(w, h)
        val advancedSize = if (advanced.visibility != GONE) AccountContentSize(advanced.measuredWidth, advanced.measuredHeight) else emptySize
        val acceptSize = if (accept.visibility != GONE) AccountContentSize(accept.measuredWidth, accept.measuredHeight) else emptySize
        natural = AccountContentSize(max(back.measuredWidth, max(advancedSize.width, acceptSize.width)),
            back.measuredHeight + max(advancedSize.height, acceptSize.height))
        if (snapNextMeasure || !present || durationScale == 0f) {
            size.snap(natural)
            snapNextMeasure = false
        } else {
            size.target(natural, playTime)
        }
        setMeasuredDimension(resolveSize(size.value.width.coerceAtLeast(0), widthMeasureSpec),
            resolveSize(size.value.height.coerceAtLeast(0), heightMeasureSpec))
        requestFrames()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        layoutStart(back)
        if (advanced.visibility != GONE) layoutStart(advanced, back.measuredHeight)
        if (accept.visibility != GONE) layoutStart(accept, back.measuredHeight)
        publish()
    }

    override fun sample(frameTime: Long, playTime: Long, durationScale: Float) {
        advancedOpacity.frame(playTime, false)
        acceptOpacity.frame(playTime, false)
        size.frame(playTime)
        if (!advancedOpacity.running && !acceptOpacity.running) {
            advanced.visibility = if (accepting) GONE else VISIBLE
            accept.visibility = if (accepting) VISIBLE else GONE
        }
        publish()
    }

    private fun publish() {
        advanced.alpha = advancedOpacity.value.coerceIn(0f, 1f)
        accept.alpha = acceptOpacity.value.coerceIn(0f, 1f)
    }

    override fun snapPresentation() {
        advancedOpacity.snap(if (accepting) 0f else 1f)
        acceptOpacity.snap(if (accepting) 1f else 0f)
        size.snap(natural)
        advanced.visibility = if (accepting) GONE else VISIBLE
        accept.visibility = if (accepting) VISIBLE else GONE
        advanced.importantForAccessibility = if (accepting) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            else advancedImportance
        accept.importantForAccessibility = if (accepting) acceptImportance
            else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        publish()
    }
}
