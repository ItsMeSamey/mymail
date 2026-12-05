package app.smallthings.email.compat.feature.account.common.ui

import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

internal data class AccountContentSize(val width: Int, val height: Int)

/** Same key as the original ContentLoadingErrorView; form edits are deliberately excluded. */
internal data class AccountStatusContentKey(val isLoading: Boolean, val error: Any?)

/** Retains outgoing account content and reuses its sampled pose if a request reverses. */
internal class AccountStatusMotion {
    internal class Scalar(initial: Float) {
        var value = initial
            private set
        var target = initial
            private set
        var running = false
            private set
        private var origin = initial
        private var velocity = 0f
        private var initialVelocity = 0f
        private var start = 0L
        private var durationMs = 0
        private var delayMs = 0

        fun target(next: Float, time: Long, duration: Int = 0, delay: Int = 0, force: Boolean = false) {
            if (!force && target == next) return
            origin = value
            initialVelocity = velocity
            target = next
            start = time
            durationMs = duration
            delayMs = delay
            running = origin != next || velocity != 0f
        }

        fun frame(time: Long, finish: Boolean) {
            if (!running) return
            val elapsed = ((time - start) / 1_000_000f - delayMs).coerceAtLeast(0f)
            if (finish || durationMs > 0 && elapsed >= durationMs) {
                snap(target)
                return
            }
            if (durationMs > 0) {
                val t = elapsed / durationMs
                val delta = target - origin
                val mix = easing.getInterpolation(t)
                value = origin + delta * mix
                val next = (t + .001f).coerceAtMost(1f)
                velocity = if (elapsed == 0f || next == t) 0f else
                    delta * (easing.getInterpolation(next) - mix) * 1000f / ((next - t) * durationMs)
            } else {
                // Critically damped size and exit-scale spring, stiffness 400 per second squared.
                val seconds = elapsed / 1000f
                val offset = origin - target
                val slope = initialVelocity + 20f * offset
                val decay = exp(-20f * seconds)
                value = target + (offset + slope * seconds) * decay
                velocity = (initialVelocity - 20f * slope * seconds) * decay
                if (abs(value - target) < .001f && abs(velocity) < .01f) snap(target)
            }
        }

        fun snap(next: Float) {
            target = next
            value = next
            velocity = 0f
            running = false
        }
    }

    private companion object {
        val easing by lazy { FastOutSlowInInterpolator() }
    }

    internal class Layer(val key: AccountStatusContentKey, entering: Boolean) {
        val alpha = Scalar(if (entering) 0f else 1f)
        val scale = Scalar(if (entering) .92f else 1f)
    }

    val layers = mutableListOf<Layer>()
    var current: Layer? = null
        private set
    private val width = Scalar(0f)
    private val height = Scalar(0f)
    val size get() = AccountContentSize(width.value.roundToInt(), height.value.roundToInt())
    private var playTime = 0.0
    private var previousFrame: Long? = null
    private var measured = false
    private var changing = false
    val running get() = layers.any { it.alpha.running || it.scale.running } || width.running || height.running

    fun target(key: AccountStatusContentKey, animate: Boolean): Boolean {
        if (current?.key == key) return false
        val previous = current
        if (!animate || previous == null) {
            layers.clear()
            current = Layer(key, entering = false).also(layers::add)
            changing = false
            width.snap(width.target)
            height.snap(height.target)
            previousFrame = null
            return true
        }
        val time = playTime.toLong()
        previous.alpha.target(0f, time, duration = 90)
        // AnimatedContent has scaleIn, but no scaleOut: its exit fallback is spring400 to1.
        previous.scale.target(1f, time, force = true)
        val next = layers.firstOrNull { it.key == key } ?: Layer(key, entering = true).also(layers::add)
        current = next
        next.alpha.target(1f, time, duration = 220, delay = 90)
        next.scale.target(1f, time, duration = 220, delay = 90, force = true)
        changing = true
        return true
    }

    fun measured(target: AccountContentSize) {
        if (measured && changing) {
            width.target(target.width.toFloat(), playTime.toLong())
            height.target(target.height.toFloat(), playTime.toLong())
        } else {
            width.snap(target.width.toFloat())
            height.snap(target.height.toFloat())
        }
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
        width.frame(playTime.toLong(), toEnd)
        height.frame(playTime.toLong(), toEnd)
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
        width.snap(width.target)
        height.snap(height.target)
        changing = false
        previousFrame = null
    }
}
