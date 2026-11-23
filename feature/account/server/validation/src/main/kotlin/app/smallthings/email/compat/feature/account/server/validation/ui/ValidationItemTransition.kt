package app.smallthings.email.compat.feature.account.server.validation.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import smallthingz.ui.MotionDurationScale
import smallthingz.ui.animation.SpringValue
import smallthingz.ui.animation.core.AnimationVector1D
import smallthingz.ui.animation.core.Spring
import smallthingz.ui.animation.core.SpringSpec
import smallthingz.ui.animation.view.AttachedFrameLoop
import smallthingz.ui.components.NativeModalWindowRuntime

/** The upstream LazyColumn has one of these stable keys, never a reordered account list. */
internal enum class ValidationItemKey { ERROR, SUCCESS, OAUTH, LOADING }

/**
 * Restores ListItem.animateItem's default appearance/disappearance springs.
 * A removed item is only a transient drawing: its View detaches before its replacement mounts.
 * This is essential for OAuth registry/effect ownership; snapshots never leave memory.
 */
internal class ValidationItemTransition(
    context: Context,
    private val owner: LifecycleOwner,
) : FrameLayout(context), AutoCloseable {
    private val runtime = NativeModalWindowRuntime(context)
    private val fadeSpec = SpringSpec<Float>(stiffness = Spring.StiffnessMediumLow)
    private var current: View? = null
    private var currentKey: ValidationItemKey? = null
    private var incoming = SpringValue.float(1f, fadeSpec)
    private val outgoing = linkedMapOf<ValidationItemKey, Ghost>()
    private var closed = false
    private val frames = AttachedFrameLoop(runtime.scope,
        { incoming.isRunning || outgoing.values.any { it.fade.isRunning } }, ::frame)
    private val lifecycle = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            runtime.setStarted(isAttachedToWindow && !closed)
        }
        override fun onStop(owner: LifecycleOwner) {
            runtime.setStarted(false)
            settle()
        }
        override fun onDestroy(owner: LifecycleOwner) = close()
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        owner.lifecycle.addObserver(lifecycle)
    }

    fun replace(key: ValidationItemKey, view: View) {
        check(!closed)
        val old = current
        val oldKey = currentKey
        val changedKey = oldKey != null && oldKey != key
        val animate = changedKey && isAttachedToWindow &&
            owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
            runtime.scope.coroutineContext[MotionDurationScale]?.scaleFactor != 0f
        // Capture before detach, but never retain an outgoing live control or callback tree.
        val capture = if (animate && old != null) capture(old) else null
        old?.cancelPendingInputEvents()
        old?.clearFocus()
        if (old != null) removeView(old)
        current = null

        if (animate && capture != null && oldKey != null) {
            outgoing.remove(oldKey)?.dispose()
            incoming.retarget(0f)
            outgoing[oldKey] = Ghost(capture.first, capture.second, incoming).also { ghost ->
                addView(ghost.view, LayoutParams(capture.second.width(), capture.second.height(),
                    Gravity.TOP or Gravity.LEFT).apply {
                    leftMargin = capture.second.left
                    topMargin = capture.second.top
                })
            }
            val returning = outgoing.remove(key)
            incoming = returning?.fade ?: SpringValue.float(0f, fadeSpec)
            returning?.dispose()
            incoming.retarget(1f)
        } else if (changedKey || old == null) {
            clearGhosts()
            incoming = SpringValue.float(1f, fadeSpec)
        }

        currentKey = key
        current = view
        addView(view, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        view.alpha = incoming.value.coerceIn(0f, 1f)
        frames.schedule()
    }

    private fun capture(view: View): Pair<Bitmap, Rect>? {
        if (!view.isLaidOut || view.width <= 0 || view.height <= 0) return null
        val visible = Rect()
        if (!view.getLocalVisibleRect(visible)) return null
        val bounds = Rect()
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                val child = view.getChildAt(index)
                if (child.visibility == VISIBLE) bounds.union(child.left, child.top, child.right, child.bottom)
            }
        } else bounds.set(0, 0, view.width, view.height)
        if (!bounds.intersect(0, 0, view.width, view.height) ||
            !bounds.intersect(visible) || bounds.isEmpty) return null
        val bitmap = try {
            Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            // A cosmetic transition must not prevent a validation result from being shown.
            return null
        }
        return try {
            view.draw(Canvas(bitmap).apply { translate(-bounds.left.toFloat(), -bounds.top.toFloat()) })
            bitmap to bounds
        } catch (_: OutOfMemoryError) {
            bitmap.recycle()
            null
        } catch (_: IllegalArgumentException) {
            bitmap.recycle()
            null
        }
    }

    private fun frame(time: Long, scale: Float) {
        if (closed) return
        incoming.frame(time, scale)
        current?.alpha = incoming.value.coerceIn(0f, 1f)
        outgoing.entries.toList().forEach { (key, ghost) ->
            ghost.fade.frame(time, scale)
            ghost.view.alpha = ghost.fade.value.coerceIn(0f, 1f)
            if (!ghost.fade.isRunning) {
                outgoing.remove(key)
                ghost.dispose()
            }
        }
    }

    private inner class Ghost(bitmap: Bitmap, val bounds: Rect,
        val fade: SpringValue<Float, AnimationVector1D>) {
        private var image: Bitmap? = bitmap
        val view = ImageView(context).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_XY
            alpha = fade.value.coerceIn(0f, 1f)
            isEnabled = false
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        fun dispose() {
            removeView(view)
            view.setImageDrawable(null)
            image?.recycle()
            image = null
        }
    }

    private fun clearGhosts() {
        outgoing.values.forEach { it.dispose() }
        outgoing.clear()
    }

    private fun settle() {
        clearGhosts()
        incoming.snapTo(1f)
        current?.alpha = 1f
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        runtime.setStarted(!closed && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        frames.attached()
    }

    override fun onDetachedFromWindow() {
        runtime.setStarted(false)
        frames.detached()
        settle()
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        settle()
        super.onConfigurationChanged(newConfig)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw != 0 && oldh != 0 && (w != oldw || h != oldh)) settle()
    }

    override fun close() {
        if (closed) return
        closed = true
        frames.close()
        runtime.close()
        owner.lifecycle.removeObserver(lifecycle)
        settle()
        removeAllViews()
        current = null
    }
}
