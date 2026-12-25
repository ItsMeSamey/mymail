package app.smallthings.email.android.provider

import android.content.Context
import app.smallthings.email.android.R
import app.smallthings.email.core.common.provider.AppNameProvider
import app.smallthings.email.core.common.provider.BrandNameProvider
import app.smallthings.email.core.ui.theme.api.ThemeProvider
import app.smallthings.email.legacy.preferences.FilePrefixProvider

internal class TbAppNameProvider(
    context: Context,
) : AppNameProvider, BrandNameProvider, FilePrefixProvider {
    override val appName: String by lazy {
        context.getString(R.string.app_name)
    }

    override val brandName: String by lazy {
        context.getString(R.string.brand_name)
    }

    override val filePrefix: String = "email"
}

internal class TbThemeProvider : ThemeProvider {
    override val appThemeResourceId = R.style.Theme_Email_DayNight
    override val dialogThemeResourceId = R.style.Theme_Email_DayNight_Dialog
    override val translucentDialogThemeResourceId = R.style.Theme_Email_DayNight_Dialog_Translucent
}
