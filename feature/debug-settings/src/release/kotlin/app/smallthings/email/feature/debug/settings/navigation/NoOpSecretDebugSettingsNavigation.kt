package app.smallthings.email.feature.debug.settings.navigation

import app.smallthings.email.core.ui.navigation.NativeRouteRegistry

object NoOpSecretDebugSettingsNavigation : SecretDebugSettingsNavigation {
    override fun registerRoutes(
        navGraphBuilder: NativeRouteRegistry,
        onBack: () -> Unit,
        onFinish: (SecretDebugSettingsRoute) -> Unit,
    ) = Unit
}
