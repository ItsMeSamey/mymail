package app.smallthings.email.core.ui.theme.api

import android.content.Context

/** Supplies the active application theme to every native feature. */
interface FeatureThemeProvider {
    fun themedContext(context: Context): Context
}
