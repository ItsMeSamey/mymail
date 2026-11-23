package app.smallthings.email.compat.feature.account.setup.ui

import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountContract
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract
import smallthingz.ui.animation.TransitionValue
import smallthingz.ui.animation.core.AnimationVector1D
import smallthingz.ui.animation.core.AnimationVector2D
import smallthingz.ui.animation.core.SpringSpec
import smallthingz.ui.animation.core.TweenSpec
import smallthingz.ui.animation.core.VectorConverter
import smallthingz.ui.unit.IntSize

/** Same key as the original ContentLoadingErrorView; form edits are deliberately excluded. */
internal data class SetupStatusContentKey(val isLoading: Boolean, val error: Any?)

internal fun setupStatusContentKey(state: Any?): SetupStatusContentKey? = when (state) {
    is AccountAutoDiscoveryContract.State -> SetupStatusContentKey(state.isLoading, state.error)
    is CreateAccountContract.State -> SetupStatusContentKey(state.isLoading, state.error)
    is SpecialFoldersContract.State -> SetupStatusContentKey(state.isLoading, state.error)
    else -> null
}

/**
 * Sampling is delegated to the pinned native Transition implementation, including raw-velocity
 * interruption. These are the upstream AnimatedContent defaults, not a new easing/clock engine.
 */
internal class SetupStatusMotion {
    internal class Layer(val key: SetupStatusContentKey, entering: Boolean) {
        val alpha = TransitionValue(
            if (entering) 0f else 1f, Float.VectorConverter,
            SpringSpec<Float>(stiffness = 1500f, visibilityThreshold = 0.01f),
        ) { AnimationVector1D(0f) }
        val scale = TransitionValue(
            if (entering) 0.92f else 1f, Float.VectorConverter,
            SpringSpec<Float>(stiffness = 1500f, visibilityThreshold = 0.01f),
        ) { AnimationVector1D(0f) }
    }

    val layers = mutableListOf<Layer>()
    var current: Layer? = null
        private set
    val size = TransitionValue(
        IntSize.Zero, IntSize.VectorConverter,
        SpringSpec<IntSize>(stiffness = 1500f, visibilityThreshold = IntSize(1, 1)),
    ) { AnimationVector2D(0f, 0f) }
    private val enter = TweenSpec<Float>(durationMillis = 220, delay = 90)
    private val exit = TweenSpec<Float>(durationMillis = 90)
    private val exitScale = SpringSpec<Float>(stiffness = 400f, visibilityThreshold = 0.01f)
    private val sizeSpec = SpringSpec<IntSize>(stiffness = 400f, visibilityThreshold = IntSize(1, 1))
    private var playTime = 0.0
    private var previousFrame: Long? = null
    private var measured = false
    private var changing = false
    val running get() = layers.any { it.alpha.running || it.scale.running } || size.running

    fun target(key: SetupStatusContentKey, animate: Boolean): Boolean {
        if (current?.key == key) return false
        val previous = current
        if (!animate || previous == null) {
            layers.clear()
            current = Layer(key, entering = false).also(layers::add)
            changing = false
            size.snap(size.target)
            previousFrame = null
            return true
        }
        val time = playTime.toLong()
        previous.alpha.target(0f, exit, time)
        // AnimatedContent has scaleIn, but no scaleOut: its exit fallback is spring400 to1.
        previous.scale.target(1f, exitScale, time, force = true)
        val next = layers.firstOrNull { it.key == key } ?: Layer(key, entering = true).also(layers::add)
        current = next
        next.alpha.target(1f, enter, time)
        next.scale.target(1f, enter, time, force = true)
        changing = true
        return true
    }

    fun measured(target: IntSize) {
        if (measured && changing) size.target(target, sizeSpec, playTime.toLong())
        else size.snap(target)
        measured = true
    }

    fun frame(nanos: Long, durationScale: Float) {
        require(durationScale >= 0f)
        val previous = previousFrame
        if (previous != null && durationScale > 0f) {
            playTime += (nanos - previous).coerceAtLeast(0L).toDouble() / durationScale
        }
        previousFrame = nanos
        val toEnd = durationScale == 0f
        layers.forEach {
            it.alpha.frame(playTime.toLong(), toEnd)
            it.scale.frame(playTime.toLong(), toEnd)
        }
        size.frame(playTime.toLong(), toEnd)
        layers.removeAll { it !== current && !it.alpha.running && !it.scale.running }
        if (!running) {
            changing = false
            previousFrame = null
        }
    }

    fun pauseClock() { previousFrame = null }

    fun finish() {
        current?.let {
            layers.clear()
            layers += it
            it.alpha.snap(1f)
            it.scale.snap(1f)
        }
        size.snap(size.target)
        changing = false
        previousFrame = null
    }
}
