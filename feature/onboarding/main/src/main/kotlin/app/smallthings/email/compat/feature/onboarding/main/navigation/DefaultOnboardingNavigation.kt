package app.smallthings.email.compat.feature.onboarding.main.navigation

import app.smallthings.email.core.ui.navigation.NativeRouteRegistry

class DefaultOnboardingNavigation : OnboardingNavigation {
    override fun registerRoutes(
        navGraphBuilder: NativeRouteRegistry,
        onBack: () -> Unit,
        onFinish: (OnboardingRoute) -> Unit,
    ) {
        navGraphBuilder.register(OnboardingRoute.Onboarding.BASE_PATH) { scope ->
            OnboardingNavHost(scope.context, scope.lifecycleOwner, onFinish, onBack)
        }
    }
}
