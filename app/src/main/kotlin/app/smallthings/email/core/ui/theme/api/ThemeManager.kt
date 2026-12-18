package app.smallthings.email.core.ui.theme.api

import androidx.annotation.StyleRes

interface ThemeManager {

    val isDarkTheme: Boolean

    @get:StyleRes
    val appThemeResourceId: Int

    @get:StyleRes
    val dialogThemeResourceId: Int

    @get:StyleRes
    val translucentDialogThemeResourceId: Int
}
