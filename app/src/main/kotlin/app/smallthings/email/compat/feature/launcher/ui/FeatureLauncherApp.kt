package app.smallthings.email.compat.feature.launcher.ui

import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.compat.feature.launcher.navigation.FeatureLauncherNavHost
import app.smallthings.email.core.ui.navigation.NativeNavigationHost
import app.smallthings.email.core.ui.theme.api.FeatureThemeProvider
import org.koin.core.context.GlobalContext

fun FeatureLauncherApp(
    activity: FragmentActivity,
    restoredState: Bundle? = null,
): NativeNavigationHost? {
    val themeProvider = GlobalContext.get().get<FeatureThemeProvider>()
    return FeatureLauncherNavHost(activity, themeProvider.themedContext(activity), restoredState)
}
