package app.smallthings.email.legacy.view

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.animation.AnimationUtils
import android.widget.ImageView
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette

class StatusIndicator @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    ToolableViewAnimator(context, attrs) {
    enum class Status { IDLE, PROGRESS, OK, ERROR }

    init {
        LayoutInflater.from(context).inflate(R.layout.status_indicator, this, true)
        bindAppearance()
    }

    fun setDisplayedChild(status: Status) = setDisplayedChild(status.ordinal)

    override fun setDisplayedChild(whichChild: Int) {
        if (whichChild == displayedChild) return
        bindAppearance()
        super.setDisplayedChild(whichChild)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindAppearance()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    private fun bindAppearance() {
        if (childCount != Status.entries.size) return
        val colors = context.nativeSemanticPalette()
        fun tint(state: Status, color: Int) {
            (getChildAt(state.ordinal) as ImageView).imageTintList = ColorStateList.valueOf(color)
        }
        tint(Status.IDLE, colors.onSurfaceVariant)
        tint(Status.OK, colors.primary)
        tint(Status.ERROR, colors.error)
        val animate = ValueAnimator.areAnimatorsEnabled()
        inAnimation = if (animate) AnimationUtils.loadAnimation(context, R.anim.fade_in) else null
        outAnimation = if (animate) AnimationUtils.loadAnimation(context, R.anim.fade_out) else null
    }
}
