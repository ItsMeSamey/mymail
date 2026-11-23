package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Build
import android.util.AttributeSet
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView
import android.widget.TextView
import androidx.core.widget.TextViewCompat
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.text.NativeTypographyRole
import kotlin.math.roundToInt

/** Native attachment surface around the existing source metadata, progress and image widgets. */
class NativeComposerAttachmentGroup @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    private var group: NativeGroupLayout? = null

    override fun onFinishInflate() {
        super.onFinishInflate()
        if (group != null) return
        val rows = (0 until childCount).map(::getChildAt)
        val ui = context.reverbUiEnvironment()
        val surface = ui.appearance.groupSurfaces.settingsGroup.create(context)
        removeAllViews()
        rows.forEach { child ->
            val source = child.layoutParams as LayoutParams
            val params = NativeGroupLayout.LayoutParams(source.width, source.height).apply {
                setMargins(source.leftMargin, source.topMargin, source.rightMargin, source.bottomMargin)
                marginStart = source.marginStart
                marginEnd = source.marginEnd
                gravity = source.gravity
            }
            surface.addRow(child, params)
        }
        addView(surface, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        group = surface
        bindAppearance()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindAppearance()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    private fun bindAppearance() {
        val surface = group ?: return
        val ui = context.reverbUiEnvironment()
        val recipe = ui.appearance.groupSurfaces.settingsGroup
        surface.setPaletteImmediately(recipe.fillColor(ui.colors), recipe.borderColor(ui.colors))
        fun text(id: Int, role: NativeTypographyRole, color: Int) {
            val view = findViewById<TextView>(id)
            val style = ui.appearance.typography[role]
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, style.fontSize.value)
            val weight = style.fontWeight?.weight ?: 400
            view.typeface = if (Build.VERSION.SDK_INT >= 28) {
                Typeface.create(view.typeface, weight, false)
            } else {
                Typeface.create(view.typeface, if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
            }
            view.letterSpacing = if (style.letterSpacing.isSp) style.letterSpacing.value / style.fontSize.value else 0f
            TextViewCompat.setLineHeight(view, TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, style.lineHeight.value, resources.displayMetrics,
            ).roundToInt())
            view.setTextColor(color)
        }
        text(R.id.attachment_name, NativeTypographyRole.BODY_MEDIUM, ui.colors.ink)
        text(R.id.attachment_size, NativeTypographyRole.BODY_SMALL, ui.colors.muted)
        findViewById<ImageView>(R.id.attachment_type).imageTintList = ColorStateList.valueOf(ui.colors.muted)
        findViewById<ImageView>(R.id.attachment_preview).setBackgroundColor(ui.colors.surface)
        findViewById<NativeIndeterminateProgressView>(R.id.progressBar).setProgressColor(ui.colors.primary)
        // Images, filenames, attachment IDs, progress visibility and delete listener stay source-owned.
    }
}
