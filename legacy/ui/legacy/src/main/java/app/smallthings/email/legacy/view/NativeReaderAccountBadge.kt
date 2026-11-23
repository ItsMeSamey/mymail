package app.smallthings.email.legacy.view

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.util.AttributeSet
import androidx.annotation.ColorInt
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment

/** An inert account label with the native group surface and the original account-color identity. */
class NativeReaderAccountBadge @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : NativeXmlTextView(context, attrs) {
    // Keep the surface off-hierarchy: the label remains the sole text/accessibility/input owner.
    private val surface = context.reverbUiEnvironment().appearance.groupSurfaces.settingsChoices.create(context)

    init {
        isClickable = false
        isFocusable = false
        surface.setPaletteImmediately(Color.TRANSPARENT, Color.TRANSPARENT)
    }

    fun setAccountColor(@ColorInt color: Int) {
        surface.setPaletteImmediately(color, Color.TRANSPARENT)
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
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        surface.draw(canvas)
        super.onDraw(canvas)
    }
}
