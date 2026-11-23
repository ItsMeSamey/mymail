package app.smallthings.email.legacy.contacts

import android.content.Context
import android.view.ContextThemeWrapper
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.getIntArray
import app.smallthings.email.legacy.ui.resolveColorAttribute
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.core.ui.theme.manager.ThemeManager

class ContactLetterBitmapConfig(
    context: Context,
    themeManager: ThemeManager,
    messageListPreferencesManager: MessageListPreferencesManager,
) {
    val hasDefaultBackgroundColor: Boolean = !messageListPreferencesManager.getConfig().isColorizeMissingContactPictures
    val defaultBackgroundColor: Int
    val backgroundColors: IntArray

    init {
        val themedContext = ContextThemeWrapper(context, themeManager.appThemeResourceId)
        val theme = themedContext.theme

        if (hasDefaultBackgroundColor) {
            defaultBackgroundColor = theme.resolveColorAttribute(R.attr.contactPictureFallbackDefaultBackgroundColor)
            backgroundColors = intArrayOf()
        } else {
            defaultBackgroundColor = 0
            backgroundColors = theme.getIntArray(R.attr.contactPictureFallbackBackgroundColors)
        }
    }
}
