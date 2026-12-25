package app.smallthings.email.legacy.ui.base.toolbar

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ActionMode
import androidx.core.animation.doOnEnd
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeWindowBackdrop

/** Retains the shared material through toolbar window-theme transitions. */
internal class MailToolbarBackdrop(
    private val owner: View,
    private val onInk: ((content: Int, muted: Int) -> Unit)? = null,
) {
    private data class Surface(val fill: Int, val dark: Boolean, val content: Int, val muted: Int)

    private var target = resolve()
    private var fill = target.fill
    private var animation: ValueAnimator? = null
    private val drawable = NativeWindowBackdrop.foreground(fill, target.dark)
    var ink = target.content
        private set

    init {
        owner.background = drawable
    }

    fun bind() {
        val surface = resolve()
        if (target == surface) {
            publishInk()
            return
        }
        animation?.cancel()
        animation = null
        target = surface
        if (fill == surface.fill || !owner.isAttachedToWindow || !owner.isShown || !ValueAnimator.areAnimatorsEnabled()) {
            paint(surface.fill)
            return
        }
        paint(fill)
        val transition = ValueAnimator.ofArgb(fill, surface.fill).apply {
            duration = 160
            interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
            addUpdateListener { paint(it.animatedValue as Int) }
            doOnEnd { if (animation === it) animation = null }
        }
        animation = transition
        transition.start()
    }

    fun settle() {
        animation?.end()
        animation = null
    }

    private fun resolve(): Surface {
        val context = owner.context
        val dark = context.nativeThemeIsDark()
        val colors = NativeSemanticPalette.resolve(context, dark)
        return Surface(colors.surfaceContainerHigh, dark, colors.onSurface, colors.onSurfaceVariant)
    }

    private fun inkOnFill(preferred: Int): Int = NativeSurfaceMaterial.pageInk(
        fill, NativeSurfaceMaterial.foregroundGrainAlpha(target.dark), preferred,
    ).toInt()

    private fun paint(color: Int) {
        fill = color
        drawable.bind(color, target.dark)
        publishInk()
    }

    private fun publishInk() {
        val consumer = onInk ?: return
        ink = inkOnFill(target.content)
        consumer(ink, inkOnFill(target.muted))
    }
}

/**
 * Keeps the existing selection callbacks and Menu as the command authority while rendering
 * selection chrome with the same native toolbar as the rest of the window.
 */
class NativeMailActionMode private constructor(
    private val activity: AppCompatActivity,
    private val normalToolbar: NativeMailToolbar,
    private val callback: Callback,
    private val fade: ToolbarFade,
    private val onFinished: (NativeMailActionMode) -> Unit,
) : ActionMode() {
    private val toolbar = NativeMailToolbar(normalToolbar.context)
    private val parent = normalToolbar.parent as ViewGroup
    private val previousVisibility = normalToolbar.visibility
    private var created = false
    private var creating = false
    private var finishRequested = false
    private var finished = false
    private var retired = false
    private var normalToolbarHidden = false
    private var titleText: CharSequence? = null
    private var subtitleText: CharSequence? = null
    private var customHeading: View? = null

    private val back = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() = finish()
    }
    private val ownerEvents = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_DESTROY) finish()
    }

    private fun start(): Boolean {
        toolbar.navigationIcon = ContextCompat.getDrawable(
            toolbar.context, androidx.appcompat.R.drawable.abc_ic_ab_back_material,
        )
        toolbar.navigationContentDescription =
            toolbar.context.getString(androidx.appcompat.R.string.abc_action_mode_done)
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.setOnMenuItemClickListener { item ->
            if (!finished && created && item.isVisible && item.isEnabled &&
                menu.findItem(item.itemId) === item &&
                activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            ) {
                callback.onActionItemClicked(this, item)
            } else {
                false
            }
        }

        try {
            creating = true
            try {
                created = callback.onCreateActionMode(this, menu)
            } finally {
                creating = false
            }
            if (!created) {
                finished = true
                retire()
                return false
            }
            if (finishRequested) {
                finish()
                return false
            }
            fade.cancelFor(normalToolbar)
            normalToolbar.visibility = View.GONE
            normalToolbarHidden = true
            parent.addView(toolbar, parent.indexOfChild(normalToolbar), normalToolbar.layoutParams)
            activity.onBackPressedDispatcher.addCallback(activity, back)
            activity.lifecycle.addObserver(ownerEvents)
            if (finished) return false
            invalidate()
            if (!finished) fade.enter(toolbar)
            return !finished
        } catch (failure: Throwable) {
            try { finish() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    override fun invalidate() {
        if (created && !finished) callback.onPrepareActionMode(this, menu)
    }

    override fun finish() {
        if (finished) return
        if (creating) {
            finishRequested = true
            return
        }
        finished = true
        // Retire input before callbacks; callbacks can synchronously start another selection.
        try {
            retire()
        } finally {
            try {
                if (created) callback.onDestroyActionMode(this)
            } finally {
                onFinished(this)
            }
        }
    }

    private fun retire() {
        if (retired) return
        retired = true
        fade.cancelFor(toolbar)
        back.remove()
        activity.lifecycle.removeObserver(ownerEvents)
        toolbar.setOnMenuItemClickListener(null)
        toolbar.setNavigationOnClickListener(null)
        try {
            toolbar.close()
        } finally {
            (toolbar.parent as? ViewGroup)?.removeView(toolbar)
            if (normalToolbarHidden) {
                normalToolbarHidden = false
                normalToolbar.visibility = previousVisibility
                fade.enter(normalToolbar)
            }
            customHeading = null
        }
    }

    override fun getMenu(): Menu = toolbar.menu
    // The public AppCompat entry point preserves app: menu attributes and the installed
    // support toolbar's themed context, without constructing a library-restricted inflater.
    override fun getMenuInflater(): MenuInflater = activity.menuInflater
    override fun getTitle(): CharSequence? = titleText
    override fun getSubtitle(): CharSequence? = subtitleText
    override fun getCustomView(): View? = customHeading

    override fun setTitle(title: CharSequence?) {
        if (finished) return
        titleText = title
        toolbar.setHeading(titleText, subtitleText)
        ViewCompat.setAccessibilityPaneTitle(toolbar, title)
    }

    override fun setTitle(resId: Int) = setTitle(toolbar.context.getString(resId))

    override fun setSubtitle(subtitle: CharSequence?) {
        if (finished) return
        subtitleText = subtitle
        toolbar.setHeading(titleText, subtitleText)
    }

    override fun setSubtitle(resId: Int) = setSubtitle(toolbar.context.getString(resId))

    override fun setCustomView(view: View?) {
        if (finished) return
        customHeading = view
        toolbar.setHeadingView(view)
    }

    /** Owns replacement before invoking callbacks, including synchronous nested starts. */
    class Controller(
        private val activity: AppCompatActivity,
        private val normalToolbar: () -> NativeMailToolbar,
    ) {
        private var current: NativeMailActionMode? = null
        private var generation = 0L
        private val fade by lazy { ToolbarFade(activity) }

        fun start(callback: Callback): NativeMailActionMode? {
            val requestedGeneration = ++generation
            val previous = current
            current = null
            previous?.finish()
            if (requestedGeneration != generation) return current

            val toolbar = normalToolbar()
            if (!canStart(activity, toolbar)) return null
            val candidate = NativeMailActionMode(activity, toolbar, callback, fade) { finished ->
                if (current === finished) current = null
            }
            current = candidate
            try {
                if (!candidate.start() && current === candidate) current = null
            } catch (failure: Throwable) {
                if (current === candidate) current = null
                throw failure
            }
            return current
        }
    }

    companion object {
        private fun canStart(activity: AppCompatActivity, toolbar: NativeMailToolbar): Boolean =
            !activity.isFinishing && activity.lifecycle.currentState != Lifecycle.State.DESTROYED &&
                toolbar.parent is ViewGroup

        fun start(
            activity: AppCompatActivity,
            normalToolbar: NativeMailToolbar,
            callback: Callback,
            onFinished: (NativeMailActionMode) -> Unit,
        ): NativeMailActionMode? {
            if (!canStart(activity, normalToolbar)) return null
            return NativeMailActionMode(activity, normalToolbar, callback, ToolbarFade(activity), onFinished)
                .takeIf { it.start() }
        }
    }
}

/**
 * One incoming surface owns one fade. Outgoing selection input and callbacks retire immediately.
 * Android applies the system animator scale once; this duration is deliberately unscaled.
 */
private class ToolbarFade(private val activity: ComponentActivity) {
    private var target: View? = null
    private var originalAlpha = 1f
    private var animator: ValueAnimator? = null

    private val ownerEvents = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) cancel()
    }
    private val attachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = cancelFor(view)
    }

    fun enter(view: View) {
        cancel()
        if (!ValueAnimator.areAnimatorsEnabled() || !view.isAttachedToWindow || !view.isShown ||
            view.windowVisibility != View.VISIBLE || view.alpha == 0f ||
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) return
        target = view
        originalAlpha = view.alpha
        val fade = ValueAnimator.ofFloat(0f, originalAlpha)
        animator = fade
        view.alpha = 0f
        view.addOnAttachStateChangeListener(attachment)
        activity.lifecycle.addObserver(ownerEvents)
        fade.duration = 160L // NativeFloatingVisibilityMotion's incoming fade.
        fade.interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
        fade.addUpdateListener {
            if (animator === fade) view.alpha = it.animatedValue as Float
        }
        fade.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (animator === animation) cancel()
            }
        })
        fade.start()
    }

    fun cancelFor(view: View) {
        if (target === view) cancel()
    }

    private fun cancel() {
        val oldAnimator = animator
        val oldTarget = target
        animator = null
        target = null
        activity.lifecycle.removeObserver(ownerEvents)
        oldTarget?.removeOnAttachStateChangeListener(attachment)
        oldAnimator?.removeAllUpdateListeners()
        oldAnimator?.removeAllListeners()
        oldAnimator?.cancel()
        oldTarget?.alpha = originalAlpha
    }
}
