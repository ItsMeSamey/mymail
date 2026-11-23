package app.smallthings.email.compat.feature.launcher.navigation

import android.os.Bundle
import app.smallthings.email.core.ui.navigation.NativeRouteRegistry

/**
 * Reject unavailable destinations before constructing any screen. In release the debug
 * registrar contributes no route; a direct target or stale saved back stack must finish,
 * without opening another destination or attempting to restore the unavailable screen.
 */
@Suppress("DEPRECATION")
internal fun areLauncherRoutesAvailable(
    registry: NativeRouteRegistry,
    startRoute: String,
    restoredState: Bundle?,
): Boolean {
    if (!registry.canResolve(startRoute)) return false
    val savedEntries = restoredState?.getParcelableArrayList<Bundle>("entries").orEmpty()
    return savedEntries.all { entry ->
        entry.getString("route")?.let(registry::canResolve) == true
    }
}
