package app.smallthings.email.android.provider

import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.ThemeProvider

internal class TbThemeProvider : ThemeProvider {
    override val appThemeResourceId = R.style.Theme_Email_DayNight
    override val dialogThemeResourceId = R.style.Theme_Email_DayNight_Dialog
    override val translucentDialogThemeResourceId = R.style.Theme_Email_DayNight_Dialog_Translucent
}
