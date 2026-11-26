package app.smallthings.email.legacy.view

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.util.AttributeSet
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.controls.textSurfaceForeground
import smallthingz.ui.controls.textSurfaceRange

/** An inert account label with the native group surface and the original account-color identity. */
class NativeReaderAccountBadge @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : NativeXmlTextView(context, attrs) {
    // Keep the surface off-hierarchy: the label remains the sole text/accessibility/input owner.
    private val surface = context.reverbUiEnvironment().appearance.groupSurfaces.settingsChoices.create(context)

    @ColorInt private var accountColor = Color.TRANSPARENT

    init {
        isClickable = false
        isFocusable = false
        surface.setPaletteImmediately(Color.TRANSPARENT, Color.TRANSPARENT)
    }

    fun setAccountColor(@ColorInt color: Int) {
        accountColor = color
        updateAccountPalette()
    }

    private fun updateAccountPalette() {
        // Account colors restored from existing settings can include alpha. Paint the same
        // opaque fill we use for contrast so the label never depends on an unknown underlay.
        val fill = if (Color.alpha(accountColor) == 255) {
            accountColor
        } else {
            ColorUtils.compositeColors(accountColor, context.nativeColorScheme().surface)
        }
        surface.setPaletteImmediately(fill, Color.TRANSPARENT)
        setTextColor(textSurfaceForeground(textSurfaceRange(fill), Color.WHITE))
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        surface.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY),
        )
        surface.layout(0, 0, w, h)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        surface.setCornerRadiusDp(context.reverbUiEnvironment().appearance.groupSurfaces.settingsChoices.cornerRadiusDp)
        surface.dispatchConfigurationChanged(newConfig)
        updateAccountPalette()
    }

    override fun onDraw(canvas: Canvas) {
        surface.draw(canvas)
        super.onDraw(canvas)
    }
}
