package app.smallthings.email.compat.feature.account.setup.navigation

import app.smallthings.email.core.ui.navigation.NativeRouteRegistry

class DefaultAccountSetupNavigation : AccountSetupNavigation {
    override fun registerRoutes(
        navGraphBuilder: NativeRouteRegistry,
        onBack: () -> Unit,
        onFinish: (AccountSetupRoute) -> Unit,
    ) {
        navGraphBuilder.register(AccountSetupRoute.AccountSetup.BASE_PATH) { scope ->
            AccountSetupNavHost(scope.context, scope.lifecycleOwner, onBack, onFinish)
        }
    }
}
