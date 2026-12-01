package app.smallthings.email.compat.feature.account.edit.navigation

import app.smallthings.email.compat.feature.account.edit.navigation.AccountEditRoute.IncomingServerSettings
import app.smallthings.email.compat.feature.account.edit.navigation.AccountEditRoute.OutgoingServerSettings
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.EditIncomingServerSettingsNavHost
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.EditOutgoingServerSettingsNavHost
import app.smallthings.email.core.ui.navigation.NativeRouteRegistry

class DefaultAccountEditNavigation : AccountEditNavigation {
    override fun registerRoutes(
        navGraphBuilder: NativeRouteRegistry,
        onBack: () -> Unit,
        onFinish: (AccountEditRoute) -> Unit,
    ) {
        navGraphBuilder.register(IncomingServerSettings.BASE_PATH, listOf("accountId")) { scope ->
            EditIncomingServerSettingsNavHost(
                context = scope.context,
                lifecycleOwner = scope.lifecycleOwner,
                accountUuid = requireNotNull(scope.arguments.getString("accountId")),
                onBack = onBack,
                onFinish = onFinish,
                viewModelStoreOwner = scope.viewModelStoreOwner,
            )
        }
        navGraphBuilder.register(AccountEditRoute.ClientIdentity.BASE_PATH, listOf("accountId")) { scope ->
            EditIncomingServerSettingsNavHost(
                context = scope.context,
                lifecycleOwner = scope.lifecycleOwner,
                accountUuid = requireNotNull(scope.arguments.getString("accountId")),
                onBack = onBack,
                onFinish = onFinish,
                viewModelStoreOwner = scope.viewModelStoreOwner,
                clientIdentityOnly = true,
            )
        }
        navGraphBuilder.register(OutgoingServerSettings.BASE_PATH, listOf("accountId")) { scope ->
            EditOutgoingServerSettingsNavHost(
                context = scope.context,
                lifecycleOwner = scope.lifecycleOwner,
                accountUuid = requireNotNull(scope.arguments.getString("accountId")),
                onBack = onBack,
                onFinish = onFinish,
                viewModelStoreOwner = scope.viewModelStoreOwner,
            )
        }
    }
}
