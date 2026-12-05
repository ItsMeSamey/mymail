package app.smallthings.email.core.ui.theme.api

import android.content.Context
import smallthingz.ui.components.NativeColorScheme
import smallthingz.ui.components.NativeUiAppearance

/**
 * The pinned library owns dynamic system colors and its pre-Android-12 fallback.
 * Resolve again for the current window; never overwrite its roles with legacy XML colors.
 */
fun Context.nativeColorScheme(): NativeColorScheme =
    NativeUiAppearance.Default.resolveColorScheme(this, nativeThemeIsDark())
