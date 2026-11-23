package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.roundToLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import smallthingz.ui.MotionDurationScale
import smallthingz.ui.animation.TransitionValue
import smallthingz.ui.animation.core.AnimationVector1D
import smallthingz.ui.animation.core.VectorConverter
import smallthingz.ui.animation.core.spring
import smallthingz.ui.animation.core.tween
import smallthingz.ui.animation.view.ViewFrameLoop

/** Account.hasError Crossfade. The caller owns the shared window runtime and badge content. */
internal class NativeDrawerBadgeMotion(
    private val host: FrameLayout,
    private val scopeProvider: () -> CoroutineScope?,
) {
    private class Scene(val error: Boolean, val view: FrameLayout, initial: Float) {
        val fade = TransitionValue(
            initial, Float.VectorConverter, spring(visibilityThreshold = 0.01f),
            { AnimationVector1D(0f) },
        )
    }

    private val scenes = linkedMapOf<Boolean, Scene>()
    private var identity: String? = null
    private var target: Boolean? = null
    private var frameScope: CoroutineScope? = null
    private var frames: ViewFrameLoop? = null
    private var startNanos: Long? = null
    private var playTime = 0L
    private val running get() = scenes.values.any { it.fade.running }

    init {
        host.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        host.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        host.isClickable = false
        host.isFocusable = false
        host.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) = finish()
        })
    }

    /**
     * Retain host across same-account row binds. Update may rebuild decoration children inside each
     * scene, but must leave the supplied scene attached. Both retained Boolean scenes get fresh data.
     */
    fun bind(
        identity: String,
        hasError: Boolean,
        animate: Boolean,
        update: (Boolean, FrameLayout) -> Unit,
    ) {
        val scope = scopeProvider()
        if (frameScope != null && frameScope !== scope) {
            finish()
            frames = null
            frameScope = null
        }
        if (this.identity != identity || target == null) {
            clear()
            this.identity = identity
            target = hasError
            createScene(hasError, 1f)
            updateScenes(update)
            publish()
            return
        }

        val changed = target != hasError
        target = hasError
        if (hasError !in scenes) createScene(hasError, 0f)
        updateScenes(update)
        if (!animate || !admitted(scope)) {
            finish()
            return
        }
        val activeScope = checkNotNull(scope)
        if (scale(activeScope) == 0f) {
            finish()
            return
        }

        if (changed) {
            scenes.values.forEach { scene ->
                // TransitionValue owns tween sampling and the source interruption spring/velocity.
                scene.fade.target(if (scene.error == hasError) 1f else 0f, tween(), playTime)
            }
        }
        publish()
        if (running) frameLoop(activeScope).request()
    }

    /** Settle this badge only; the shared drawer scope belongs to the caller. */
    fun finish() {
        frames?.cancel()
        startNanos = null
        playTime = 0L
        val current = target ?: return
        scenes.values.forEach { it.fade.snap(if (it.error == current) 1f else 0f) }
        removeRetired()
        publish()
    }

    /** Recycling or a new account must not carry another account's scene or clock ownership. */
    fun clear() {
        frames?.cancel()
        frames = null
        frameScope = null
        startNanos = null
        playTime = 0L
        scenes.values.forEach { host.removeView(it.view) }
        scenes.clear()
        identity = null
        target = null
    }

    private fun createScene(error: Boolean, initial: Float) {
        val view = FrameLayout(host.context).apply {
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            isClickable = false
            isFocusable = false
            alpha = initial
        }
        scenes[error] = Scene(error, view, initial)
        host.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun updateScenes(update: (Boolean, FrameLayout) -> Unit) {
        scenes.values.forEach { scene ->
            update(scene.error, scene.view)
            decorationOnly(scene.view)
        }
    }

    private fun decorationOnly(view: View) {
        view.setOnClickListener(null)
        view.setOnLongClickListener(null)
        view.setOnTouchListener(null)
        view.isClickable = false
        view.isLongClickable = false
        view.isFocusable = false
        if (view is ViewGroup) {
            view.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            for (index in 0 until view.childCount) decorationOnly(view.getChildAt(index))
        }
    }

    private fun admitted(scope: CoroutineScope?) =
        scope?.isActive == true && host.isAttachedToWindow && host.isShown

    private fun scale(scope: CoroutineScope) =
        scope.coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f

    private fun frameLoop(scope: CoroutineScope): ViewFrameLoop {
        if (frameScope !== scope || frames == null) {
            frames?.cancel()
            frameScope = scope
            frames = ViewFrameLoop(host, scope, { running }, ::sampleFrame)
        }
        return checkNotNull(frames)
    }

    private fun sampleFrame(time: Long, durationScale: Float) {
        val scope = scopeProvider()
        if (!admitted(scope) || frameScope !== scope) {
            finish()
            return
        }
        // The native window provides unscaled frame times and current scale. Divide once, as the
        // library's NativeExpansionMotion does; native TransitionValue owns every interpolation.
        val first = startNanos ?: time.also { startNanos = it }
        playTime = if (durationScale == 0f) 0L else ((time - first) / durationScale.toDouble()).roundToLong()
        scenes.values.forEach { it.fade.frame(playTime, durationScale == 0f) }
        if (!running) {
            removeRetired()
            startNanos = null
            playTime = 0L
        }
        publish()
    }

    private fun removeRetired() {
        val retired = scenes.keys.filter { it != target }
        retired.forEach { error ->
            scenes.remove(error)?.let { host.removeView(it.view) }
        }
    }

    private fun publish() {
        scenes.values.forEach { scene ->
            scene.view.alpha = scene.fade.value.coerceIn(0f, 1f)
            scene.view.importantForAccessibility = if (scene.error == target) {
                View.IMPORTANT_FOR_ACCESSIBILITY_NO
            } else {
                scene.view.clearFocus()
                View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
        }
    }
}
