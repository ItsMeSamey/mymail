package app.smallthings.email.legacy.view

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import androidx.appcompat.R as AppCompatR
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeWindowBackdrop

/** An inert account label with the native group surface and the original account-color identity. */
class NativeReaderAccountBadge @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : NativeXmlTextView(context, attrs) {
    private val surface = NativeWindowBackdrop.foreground(Color.TRANSPARENT, darkWindow())
    private fun darkWindow() = NativeSurfaceMaterial.isDark(context, AppCompatR.attr.isLightTheme)
    private val clip = Path()

    @ColorInt private var accountColor = Color.TRANSPARENT

    init {
        isClickable = false
        isFocusable = false
        // Keep single-line transformation and end ellipsis, but lay RTL text out at the badge's width.
        setHorizontallyScrolling(false)
        surface.callback = this
    }

    fun setAccountColor(@ColorInt color: Int) {
        accountColor = color
        updateAccountPalette()
    }

    private fun updateAccountPalette() {
        // Account colors restored from existing settings can include alpha. Paint the same
        // opaque fill we use for contrast so the label never depends on an unknown underlay.
        val dark = darkWindow()
        val fill = if (Color.alpha(accountColor) == 255) {
            accountColor
        } else {
            ColorUtils.compositeColors(accountColor, NativeSurfaceMaterial.pageColor(context, dark))
        }
        surface.bind(fill, dark)
        setTextColor(NativeSurfaceMaterial.pageInk(fill, NativeSurfaceMaterial.foregroundGrainAlpha(dark), Color.WHITE).toInt())
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateBounds(w, h)
    }

    private fun updateBounds(w: Int, h: Int) {
        val radius = minOf(16f * resources.displayMetrics.density, minOf(w, h) * .5f)
        surface.setBounds(0, 0, w, h)
        clip.rewind()
        clip.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius, radius, Path.Direction.CW)
    }

    override fun invalidateDrawable(drawable: Drawable) {
        if (drawable === surface) invalidate() else super.invalidateDrawable(drawable)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateBounds(width, height)
        updateAccountPalette()
    }

    override fun onDraw(canvas: Canvas) {
        val save = canvas.save()
        // The chip fills the view's viewport while TextView scrolls its line within it.
        canvas.translate(scrollX.toFloat(), scrollY.toFloat())
        canvas.clipPath(clip)
        surface.draw(canvas)
        canvas.restoreToCount(save)
        super.onDraw(canvas)
    }
}
