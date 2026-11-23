package app.smallthings.email.feature.debug.settings.navigation

import app.smallthings.email.core.ui.navigation.NativeRouteRegistry
import app.smallthings.email.feature.debug.settings.SecretDebugSettingsScreen

internal class DefaultSecretDebugSettingsNavigation : SecretDebugSettingsNavigation {
    override fun registerRoutes(
        navGraphBuilder: NativeRouteRegistry,
        onBack: () -> Unit,
        onFinish: (SecretDebugSettingsRoute) -> Unit,
    ) {
        navGraphBuilder.register(
            basePath = SecretDebugSettingsRoute.SECRET_DEBUG_SETTINGS_BASE_PATH,
            argumentNames = listOf("tab"),
        ) { scope ->
            val tab = scope.arguments.getString("tab")?.let { name ->
                SecretDebugSettingsRoute.Tab.entries.find { it.name == name }
            } ?: SecretDebugSettingsRoute.Tab.Notification
            SecretDebugSettingsScreen(
                scope = scope,
                starterTab = tab,
                onNavigateBack = onBack,
                onFinish = { onFinish(SecretDebugSettingsRoute(it)) },
            )
        }
    }
}
