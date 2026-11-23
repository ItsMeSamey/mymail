package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.TypedArray
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import androidx.preference.DialogPreference
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.legacy.ui.R

/** ARGB integer storage and the existing twenty color choices are unchanged. */
class ReverbColorPreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.dialogPreferenceStyle, defStyleRes: Int = 0,
) : DialogPreference(context, attrs, defStyleAttr, defStyleRes) {
    private var selectedColor = 0
    var color: Int
        get() = selectedColor
        set(value) {
            if (selectedColor == value) return
            selectedColor = value
            persistInt(value)
            notifyChanged()
        }
    val colors: IntArray = intArrayOf(
        0xFFF6402C.toInt(), 0xFFEB1460.toInt(), 0xFF9C1AB1.toInt(), 0xFF6633B9.toInt(),
        0xFF3D4DB7.toInt(), 0xFF1093F5.toInt(), 0xFF00A6F6.toInt(), 0xFF00BBD5.toInt(),
        0xFF009687.toInt(), 0xFF46AF4A.toInt(), 0xFF88C440.toInt(), 0xFFCCDD1E.toInt(),
        0xFFFFEC16.toInt(), 0xFFFFC100.toInt(), 0xFFFF9800.toInt(), 0xFFFF5505.toInt(),
        0xFF7A5547.toInt(), 0xFF9D9D9D.toInt(), 0xFF5E7C8B.toInt(), 0xFF000000.toInt(),
    )
    val colorLabels: Array<String> get() = context.resources.getStringArray(R.array.settings_color_names)

    init { layoutResource = R.layout.preference_reverb }

    override fun onGetDefaultValue(array: TypedArray, index: Int): Any = array.getColor(index, 0)
    override fun onSetInitialValue(defaultValue: Any?) {
        selectedColor = getPersistedInt(defaultValue as? Int ?: 0)
        notifyChanged()
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        bindNative(holder, this)
    }
}

/** A noninteractive color glyph in a native settings row; selection remains owned by that row. */
internal class ColorSwatchDrawable(color: Int, border: Int) : Drawable() {
    var color = color
        set(value) { field = value; invalidateSelf() }
    var border = border
        set(value) { field = value; invalidateSelf() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(canvas: Canvas) {
        val radius = minOf(bounds.width(), bounds.height()) / 2f
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawCircle(cx, cy, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = border
        canvas.drawCircle(cx, cy, (radius - .5f).coerceAtLeast(0f), paint)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
