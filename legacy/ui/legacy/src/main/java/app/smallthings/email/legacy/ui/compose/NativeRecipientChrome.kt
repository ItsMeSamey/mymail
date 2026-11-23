package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance
import android.util.TypedValue
import androidx.core.graphics.ColorUtils
import app.smallthings.email.core.ui.theme.api.nativePalette
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.R as NativeThemeR

/** Shared paint cache for retained rows and off-hierarchy token snapshots; never owns editor state. */
internal class RecipientChromePalette(private val context: Context) {
    var ui = context.reverbUiEnvironment()
        private set
    private val surfaceValue = TypedValue()
    private var configuration = Int.MIN_VALUE
    private var themeSurface = 0
    var accent: Int = ui.colors.primary
        private set

    init {
        refresh()
    }

    /** A token does not receive hierarchy configuration callbacks; sample only paint identity at draw time. */
    fun refresh(): Boolean {
        val currentConfiguration = context.resources.configuration.hashCode()
        val resolved = context.theme.resolveAttribute(NativeThemeR.attr.colorSurface, surfaceValue, true)
        val currentSurface = if (resolved &&
            surfaceValue.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT) {
            surfaceValue.data
        } else context.nativePalette().surface
        if (configuration == currentConfiguration && themeSurface == currentSurface) return false
        configuration = currentConfiguration
        themeSurface = currentSurface
        ui = context.reverbUiEnvironment()
        val colors = ui.colors
        val recipe = ui.appearance.groupSurfaces.settingsChoices
        // The same match span is drawn in selected and unselected rows. Keep it legible in both.
        accent = colors.primary.takeIf {
            ColorUtils.calculateContrast(it, recipe.fillColor(colors)) >= 4.5 &&
                ColorUtils.calculateContrast(it, colors.surfaceContainerHighest) >= 4.5
        } ?: colors.onSurface
        return true
    }
}

/** Matching boundaries remain owned by RecipientAdapter; only the match ink follows the native palette. */
class NativeRecipientHighlightSpan(context: Context) : CharacterStyle(), UpdateAppearance {
    private val chrome = RecipientChromePalette(context)

    override fun updateDrawState(textPaint: TextPaint) {
        chrome.refresh()
        textPaint.color = chrome.accent
    }
}
