package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.util.AttributeSet
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.MailFormGroup

/** Native attachment surface around the existing source metadata, progress and image widgets. */
class NativeComposerAttachmentGroup @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    private var group: MailFormGroup? = null

    override fun onFinishInflate() {
        super.onFinishInflate()
        if (group != null) return
        val rows = (0 until childCount).map(::getChildAt)
        val surface = MailFormGroup(context)
        removeAllViews()
        for (child in rows) surface.addView(child)
        addView(surface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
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
        val dark = context.nativeThemeIsDark()
        val colors = context.nativeSemanticPalette(dark)
        surface.bindPalette(context.nativeReaderPalette(), dark)
        findViewById<TextView>(R.id.attachment_name).setTextColor(colors.onSurface)
        findViewById<TextView>(R.id.attachment_size).setTextColor(colors.onSurfaceVariant)
        findViewById<ImageView>(R.id.attachment_type).imageTintList = ColorStateList.valueOf(colors.onSurfaceVariant)
        findViewById<ImageView>(R.id.attachment_preview).setBackgroundColor(colors.surface)
        findViewById<NativeIndeterminateProgressView>(R.id.progressBar).setProgressColor(colors.primary)
    }
}
