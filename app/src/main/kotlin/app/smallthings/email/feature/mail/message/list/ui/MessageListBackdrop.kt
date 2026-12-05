package app.smallthings.email.legacy.ui.messagelist

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.ProgressBar
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeWindowBackdrop

/** The list owns its paper through configuration changes, while rows and pull gestures keep their views. */
internal class MessageListBackdrop(private val view: View, color: Int, dark: Boolean) {
    private val paper = NativeWindowBackdrop(color, dark)
    private var fill = color
    private var goal = color
    private var darkWindow = dark
    private var transition: ValueAnimator? = null

    init { view.background = paper }

    fun bind(color: Int, dark: Boolean) {
        if (darkWindow != dark) {
            darkWindow = dark
            paper.bind(fill, dark)
        }
        if (goal == color) return
        transition?.cancel()
        transition = null
        goal = color
        if (!view.isShown || !view.isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled()) {
            paint(color)
            return
        }
        transition = ValueAnimator.ofArgb(fill, goal).apply {
            duration = 160
            interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
            addUpdateListener { paint(it.animatedValue as Int) }
            start()
        }
    }

    fun retire() {
        transition?.cancel()
        transition = null
    }

    private fun paint(color: Int) {
        fill = color
        paper.bind(color, darkWindow)
    }
}

internal fun SwipeRefreshLayout.bindMessageListIndicator(colors: NativeSemanticPalette) {
    setColorSchemeColors(colors.onSurfaceVariant)
    setProgressBackgroundColorSchemeColor(colors.surfaceContainerHigh)
}

internal fun ProgressBar.bindMessageListProgress(colors: NativeSemanticPalette) {
    val tint = ColorStateList.valueOf(colors.primary)
    progressTintList = tint
    indeterminateTintList = tint
    progressBackgroundTintList = ColorStateList.valueOf((colors.primary and 0x00ffffff) or 0x22000000)
}
