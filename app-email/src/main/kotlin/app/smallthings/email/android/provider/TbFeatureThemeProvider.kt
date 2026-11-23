package app.smallthings.email.android.provider

import android.content.Context
import app.smallthings.email.core.ui.theme.api.FeatureThemeProvider

internal class TbFeatureThemeProvider : FeatureThemeProvider {
    override fun themedContext(context: Context): Context = context
}
