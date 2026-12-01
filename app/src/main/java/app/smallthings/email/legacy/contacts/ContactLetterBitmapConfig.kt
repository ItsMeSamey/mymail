package app.smallthings.email.legacy.contacts

import android.content.Context
import android.view.ContextThemeWrapper
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.getIntArray
import app.smallthings.email.legacy.ui.resolveColorAttribute
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.core.ui.theme.manager.ThemeManager

class ContactLetterBitmapConfig internal constructor(context: Context, colorize: Boolean) {
    constructor(context: Context, themeManager: ThemeManager, messageListPreferencesManager: MessageListPreferencesManager) :
        this(ContextThemeWrapper(context, themeManager.appThemeResourceId), messageListPreferencesManager.getConfig().isColorizeMissingContactPictures)

    val hasDefaultBackgroundColor: Boolean = !colorize
    val defaultBackgroundColor: Int
    val backgroundColors: IntArray

    init {
        val theme = context.theme

        if (hasDefaultBackgroundColor) {
            defaultBackgroundColor = theme.resolveColorAttribute(R.attr.contactPictureFallbackDefaultBackgroundColor)
            backgroundColors = intArrayOf()
        } else {
            defaultBackgroundColor = 0
            backgroundColors = theme.getIntArray(R.attr.contactPictureFallbackBackgroundColors)
        }
    }
}
