package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance
import android.util.TypedValue
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.NativeSurfaceMaterial
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.android.R as NativeThemeR
import smallthingz.ui.common.ControlTheme
import smallthingz.ui.email.emailRecipientMatchColor

/** Shared paint cache for retained rows and off-hierarchy token snapshots; never owns editor state. */
internal class RecipientChromePalette(private val context: Context) {
    var ui = context.reverbUiEnvironment()
        private set
    private val surfaceValue = TypedValue()
    private var configuration = context.resources.configuration.hashCode()
    private var themeSurface = currentSurface()
    var theme = ControlTheme.resolve(context, ui.darkTheme)
        private set
    var accent: Int = emailRecipientMatchColor(theme)
        private set

    private fun currentSurface(): Int {
        val resolved = context.theme.resolveAttribute(NativeThemeR.attr.colorSurface, surfaceValue, true)
        return if (resolved &&
            surfaceValue.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT) {
            surfaceValue.data
        } else NativeSurfaceMaterial.pageColor(context, context.nativeThemeIsDark())
    }

    /** A token does not receive hierarchy configuration callbacks; sample only paint identity at draw time. */
    fun refresh(): Boolean {
        val currentConfiguration = context.resources.configuration.hashCode()
        val currentSurface = currentSurface()
        if (configuration == currentConfiguration && themeSurface == currentSurface) return false
        configuration = currentConfiguration
        themeSurface = currentSurface
        ui = context.reverbUiEnvironment()
        theme = ControlTheme.resolve(context, ui.darkTheme)
        accent = emailRecipientMatchColor(theme)
        return true
    }
}

/** Matching boundaries remain owned by RecipientAdapter; only the match ink follows the native palette. */
internal class NativeRecipientHighlightSpan(private val chrome: RecipientChromePalette) : CharacterStyle(), UpdateAppearance {
    override fun updateDrawState(textPaint: TextPaint) {
        textPaint.color = chrome.accent
    }
}
