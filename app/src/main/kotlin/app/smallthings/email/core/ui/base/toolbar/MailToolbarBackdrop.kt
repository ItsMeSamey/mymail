package app.smallthings.email.legacy.ui.base.toolbar

import android.animation.ValueAnimator
import android.view.View
import android.view.animation.PathInterpolator
import androidx.core.animation.doOnEnd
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
