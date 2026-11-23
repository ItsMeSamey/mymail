package app.smallthings.email.core.ui.animation.manager

import android.animation.ValueAnimator

interface AnimationManager {
    fun shouldShowAnimations(): Boolean
}

/** App motion always follows the device accessibility and animation settings. */
class DefaultAnimationManager : AnimationManager {
    override fun shouldShowAnimations(): Boolean = ValueAnimator.areAnimatorsEnabled()
}
