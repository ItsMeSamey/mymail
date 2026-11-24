package app.smallthings.email.feature.account.settings.impl

import android.view.View
import app.smallthings.email.core.ui.navigation.NativeRouteRegistry
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.settings.api.AccountAvatarEditor
import app.smallthings.email.feature.account.settings.api.AccountSettingsNavigation
import app.smallthings.email.feature.account.settings.api.AccountSettingsRoute
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsScreen
import app.smallthings.email.feature.account.settings.impl.ui.readingMail.ReadingMailSettingsScreen
import app.smallthings.email.feature.account.settings.impl.ui.syncAndNotifications.SyncAndNotificationsScreen
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsScreen
import app.smallthings.email.feature.account.settings.impl.ui.sendingMail.SendingMailSettingsScreen
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.advanced.AdvancedFetchingMailSettingsScreen
import app.smallthings.email.feature.account.settings.impl.ui.search.SearchSettingsScreen

internal class DefaultAccountSettingsNavigation(
    private val avatarEditor: AccountAvatarEditor,
) : AccountSettingsNavigation {
    override fun registerRoutes(
        navGraphBuilder: NativeRouteRegistry,
        onBack: () -> Unit,
        onFinish: (AccountSettingsRoute) -> Unit,
    ) {
        navGraphBuilder.register(AccountSettingsRoute.GeneralSettings.BASE_PATH, listOf("accountId")) { scope ->
            GeneralSettingsScreen(
                context = scope.context,
                lifecycleOwner = scope.lifecycleOwner,
                viewModelStoreOwner = scope.viewModelStoreOwner,
                accountId = AccountIdFactory.of(requireNotNull(scope.arguments.getString("accountId"))),
                onBack = onBack,
                avatarEditor = avatarEditor,
            )
        }
        navGraphBuilder.register(AccountSettingsRoute.ReadingMailSettings.BASE_PATH, listOf("accountId")) { scope ->
            ReadingMailSettingsScreen(
                context = scope.context,
                lifecycleOwner = scope.lifecycleOwner,
                viewModelStoreOwner = scope.viewModelStoreOwner,
                accountId = AccountIdFactory.of(requireNotNull(scope.arguments.getString("accountId"))),
                onBack = onBack,
            )
        }
        navGraphBuilder.register(AccountSettingsRoute.SyncAndNotificationSettings.BASE_PATH, listOf("accountId")) { scope ->
            SyncAndNotificationsScreen(
                context = scope.context,
                lifecycleOwner = scope.lifecycleOwner,
                viewModelStoreOwner = scope.viewModelStoreOwner,
                accountId = AccountIdFactory.of(requireNotNull(scope.arguments.getString("accountId"))),
                onBack = onBack,
            )
        }
        navGraphBuilder.register(AccountSettingsRoute.FetchingMailSettings.BASE_PATH, listOf("accountId")) { scope ->
            FetchingMailSettingsScreen(
                context = scope.context,
                lifecycleOwner = scope.lifecycleOwner,
                viewModelStoreOwner = scope.viewModelStoreOwner,
                accountId = AccountIdFactory.of(requireNotNull(scope.arguments.getString("accountId"))),
                onBack = onBack,
            )
        }
        navGraphBuilder.register(AccountSettingsRoute.SendingMailSettings.BASE_PATH, listOf("accountId")) { scope ->
            SendingMailSettingsScreen(
                context = scope.context,
                lifecycleOwner = scope.lifecycleOwner,
                viewModelStoreOwner = scope.viewModelStoreOwner,
                accountId = AccountIdFactory.of(requireNotNull(scope.arguments.getString("accountId"))),
                onBack = onBack,
            )
        }
        navGraphBuilder.register(AccountSettingsRoute.AdvancedFetchingMailSettings.BASE_PATH, listOf("accountId")) { scope ->
            AdvancedFetchingMailSettingsScreen(
                context = scope.context,
                lifecycleOwner = scope.lifecycleOwner,
                viewModelStoreOwner = scope.viewModelStoreOwner,
                accountId = AccountIdFactory.of(requireNotNull(scope.arguments.getString("accountId"))),
                onBack = onBack,
            )
        }
        navGraphBuilder.register(AccountSettingsRoute.SearchSettings.BASE_PATH, listOf("accountId")) { scope ->
            SearchSettingsScreen(
                context = scope.context,
                lifecycleOwner = scope.lifecycleOwner,
                viewModelStoreOwner = scope.viewModelStoreOwner,
                accountId = AccountIdFactory.of(requireNotNull(scope.arguments.getString("accountId"))),
                onBack = onBack,
            )
        }
        navGraphBuilder.register(AccountSettingsRoute.CompositionSettings.BASE_PATH, listOf("accountId")) { scope ->
            val accountId = requireNotNull(scope.arguments.getString("accountId"))
            View(scope.context).also { it.post { onFinish(AccountSettingsRoute.CompositionSettings(accountId)) } }
        }
        navGraphBuilder.register(AccountSettingsRoute.ManageIdentities.BASE_PATH, listOf("accountId")) { scope ->
            val accountId = requireNotNull(scope.arguments.getString("accountId"))
            View(scope.context).also { it.post { onFinish(AccountSettingsRoute.ManageIdentities(accountId)) } }
        }
    }
}
