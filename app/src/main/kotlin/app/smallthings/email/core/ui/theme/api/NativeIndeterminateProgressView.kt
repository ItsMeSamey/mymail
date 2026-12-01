package app.smallthings.email.core.ui.theme.api

import app.smallthings.email.android.R

import android.content.Context
import android.content.res.Configuration
import android.provider.Settings
import android.util.AttributeSet
import android.view.Gravity
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.annotation.ColorInt
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import smallthingz.ui.components.NativeCircularProgress
import smallthingz.ui.components.NativeForeground
import smallthingz.ui.platform.AndroidUiDispatcher
import smallthingz.ui.runtime.MonotonicFrameClock

/**
 * XML/ordinary-window host for the released native indeterminate indicator.
 *
 * Framework spinner styles supply measurement metadata only. NativeCircularProgress owns drawing,
 * frame scheduling, visibility and animator-scale observation; this host supplies owner admission.
 * This is deliberately not a determinate ProgressBar and has no progress/max API.
 */
class NativeIndeterminateProgressView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.progressBarStyle,
) : FrameLayout(context, attrs, defStyleAttr) {
    private val dispatcher = AndroidUiDispatcher.Main
    private val frameScope = CoroutineScope(SupervisorJob() + dispatcher)
    private var explicitOwner: LifecycleOwner? = null
    private var observedOwner: LifecycleOwner? = null
    private var attached = false
    private var explicitColor: Int? = null
    private val lifecycleObserver = LifecycleEventObserver { _, _ -> updatePresentation() }
    private val indicator = NativeCircularProgress(
        context = context,
        color = context.nativeColorScheme().primary,
        frames = checkNotNull(dispatcher[MonotonicFrameClock]),
        scope = frameScope,
        durationScale = {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        },
    ).apply {
        setPresentationActive(false)
        // The XML host owns the resource ID/content description and exposes one progress node.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val preferredWidth: Int
    private val preferredHeight: Int

    init {
        val values = context.obtainStyledAttributes(
            attrs,
            R.styleable.NativeIndeterminateProgressView,
            defStyleAttr,
            0,
        )
        try {
            // Same min/max/intrinsic calculation as an indeterminate framework ProgressBar.
            // Do not keep or draw the framework drawable.
            val drawable = values.getDrawable(R.styleable.NativeIndeterminateProgressView_android_indeterminateDrawable)
            val minimumWidth = values.getDimensionPixelSize(R.styleable.NativeIndeterminateProgressView_android_minWidth, 24)
            val maximumWidth = values.getDimensionPixelSize(R.styleable.NativeIndeterminateProgressView_android_maxWidth, 48)
            val minimumHeight = values.getDimensionPixelSize(R.styleable.NativeIndeterminateProgressView_android_minHeight, 24)
            val maximumHeight = values.getDimensionPixelSize(R.styleable.NativeIndeterminateProgressView_android_maxHeight, 48)
            preferredWidth = drawable?.let { maxOf(minimumWidth, minOf(maximumWidth, it.intrinsicWidth)) } ?: 0
            preferredHeight = drawable?.let { maxOf(minimumHeight, minOf(maximumHeight, it.intrinsicHeight)) } ?: 0
        } finally {
            values.recycle()
        }
        if (importantForAccessibility == IMPORTANT_FOR_ACCESSIBILITY_AUTO) {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        isFocusable = false
        addView(indicator, LayoutParams(0, 0, Gravity.CENTER))
    }

    /** Optional explicit owner for a retained programmatic screen; XML uses the view-tree owner. */
    fun bindOwner(owner: LifecycleOwner) {
        if (explicitOwner === owner) return
        explicitOwner = owner
        if (attached) observeOwner(owner)
    }

    fun setProgressColor(@ColorInt color: Int) {
        explicitColor = color
        indicator.setColor(color)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        bindWindowPaint()
        observeOwner(explicitOwner ?: findViewTreeLifecycleOwner())
    }

    override fun onDetachedFromWindow() {
        attached = false
        indicator.setPresentationActive(false)
        observedOwner?.lifecycle?.removeObserver(lifecycleObserver)
        observedOwner = null
        // Cancel outstanding native frame work without poisoning this retained view's next attach.
        frameScope.coroutineContext.cancelChildren()
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindWindowPaint()
    }

    private fun bindWindowPaint() {
        val colors = context.nativeColorScheme()
        NativeForeground.bindProgress(indicator, colors.pageControls)
        indicator.setColor(explicitColor ?: colors.primary)
    }

    private fun observeOwner(owner: LifecycleOwner?) {
        if (observedOwner !== owner) {
            observedOwner?.lifecycle?.removeObserver(lifecycleObserver)
            observedOwner = owner
            owner?.lifecycle?.addObserver(lifecycleObserver)
        }
        updatePresentation()
    }

    private fun updatePresentation() {
        indicator.setPresentationActive(
            attached && observedOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true,
        )
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredWidth = preferredWidth + paddingLeft + paddingRight
        val desiredHeight = preferredHeight + paddingTop + paddingBottom
        setMeasuredDimension(
            resolveSizeAndState(desiredWidth, widthMeasureSpec, 0),
            resolveSizeAndState(desiredHeight, heightMeasureSpec, 0),
        )
        val side = minOf(
            (measuredWidth - paddingLeft - paddingRight).coerceAtLeast(0),
            (measuredHeight - paddingTop - paddingBottom).coerceAtLeast(0),
        )
        val exact = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
        indicator.measure(exact, exact)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val childLeft = paddingLeft + (width - paddingLeft - paddingRight - indicator.measuredWidth) / 2
        val childTop = paddingTop + (height - paddingTop - paddingBottom - indicator.measuredHeight) / 2
        indicator.layout(
            childLeft, childTop,
            childLeft + indicator.measuredWidth, childTop + indicator.measuredHeight,
        )
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.ProgressBar"
        info.rangeInfo = null
        AccessibilityNodeInfoCompat.wrap(info).stateDescription =
            context.getString(smallthingz.ui.R.string.in_progress)
    }
}
