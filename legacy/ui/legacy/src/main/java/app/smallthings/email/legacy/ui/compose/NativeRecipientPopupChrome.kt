package app.smallthings.email.legacy.ui.compose

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import kotlin.math.roundToInt
import smallthingz.ui.controls.ControlStyle

/**
 * Shared paint for the autocomplete and contact-address windows. The platform still positions
 * them against the field and handles keyboard navigation and autocomplete selection.
 */
class NativeRecipientPopupChrome(private val context: Context) {
    private val chrome = RecipientChromePalette(context)
    private var renderedEnvironment = chrome.ui
    private var shape = createShape()

    fun background(): Drawable {
        chrome.refresh()
        if (renderedEnvironment !== chrome.ui) {
            renderedEnvironment = chrome.ui
            shape = createShape()
        }
        // Android windows mutate their backgrounds independently.
        return checkNotNull(shape.constantState).newDrawable(context.resources).mutate()
    }

    private fun createShape(): Drawable {
        val ui = chrome.ui
        val recipe = ui.appearance.modals.anchoredPanel
        val controls = ControlStyle(context, ui.colors.pageControls)
        val padding = controls.dp(recipe.verticalPaddingDp.roundToInt())
        val surface = controls.shape(recipe.surfaceColor(ui.colors), recipe.cornerRadiusDp.roundToInt(), ui.colors.border)
        return LayerDrawable(arrayOf(surface)).apply { setPadding(padding, padding, padding, padding) }
    }
}
