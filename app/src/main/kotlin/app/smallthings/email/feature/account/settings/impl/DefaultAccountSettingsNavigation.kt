package app.smallthings.email.feature.account.settings.impl

import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.core.ui.navigation.NativeRouteRegistry
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.settings.api.AccountAvatarEditor
import app.smallthings.email.feature.account.settings.api.AccountSettingsNavigation
import app.smallthings.email.feature.account.settings.api.AccountSettingsRoute
import app.smallthings.email.feature.account.settings.api.AccountSettingsRoute.CompositionSettings
import app.smallthings.email.feature.account.settings.api.AccountSettingsRoute.GeneralSettings
import app.smallthings.email.feature.account.settings.api.AccountSettingsRoute.ManageIdentities
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsScreen
import app.smallthings.email.feature.account.settings.impl.ui.readingMail.ReadingMailSettingsScreen
import app.smallthings.email.feature.account.settings.impl.ui.search.SearchSettingsScreen

internal class DefaultAccountSettingsNavigation(
    private val avatarEditor: AccountAvatarEditor,
) : AccountSettingsNavigation {
    override fun registerRoutes(
        navGraphBuilder: NativeRouteRegistry,
        onBack: () -> Unit,
        onFinish: (AccountSettingsRoute) -> Unit,
    ) {
        navGraphBuilder.register(GeneralSettings.BASE_PATH, listOf("accountId")) { scope ->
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
        val overview = ::GeneralSettings
        navGraphBuilder.registerCommand(AccountSettingsRoute.SyncAndNotificationSettings.BASE_PATH, onFinish, overview)
        navGraphBuilder.registerCommand(AccountSettingsRoute.FetchingMailSettings.BASE_PATH, onFinish, overview)
        navGraphBuilder.registerCommand(AccountSettingsRoute.SendingMailSettings.BASE_PATH, onFinish, overview)
        navGraphBuilder.registerCommand(AccountSettingsRoute.AdvancedFetchingMailSettings.BASE_PATH, onFinish, overview)
        navGraphBuilder.register(AccountSettingsRoute.SearchSettings.BASE_PATH, listOf("accountId")) { scope ->
            SearchSettingsScreen(
                context = scope.context,
                lifecycleOwner = scope.lifecycleOwner,
                viewModelStoreOwner = scope.viewModelStoreOwner,
                accountId = AccountIdFactory.of(requireNotNull(scope.arguments.getString("accountId"))),
                onBack = onBack,
            )
        }
        navGraphBuilder.registerCommand(CompositionSettings.BASE_PATH, onFinish, ::CompositionSettings)
        navGraphBuilder.registerCommand(ManageIdentities.BASE_PATH, onFinish, ::ManageIdentities)
    }

    private fun NativeRouteRegistry.registerCommand(
        basePath: String,
        onFinish: (AccountSettingsRoute) -> Unit,
        destination: (String) -> AccountSettingsRoute,
    ) {
        register(basePath, listOf("accountId")) { scope ->
            val route = destination(requireNotNull(scope.arguments.getString("accountId")))
            val view = View(scope.context)
            scope.lifecycleOwner.lifecycle.addObserver(object : LifecycleEventObserver {
                private var forwarded = false

                override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                    if (event != Lifecycle.Event.ON_RESUME) return
                    view.post {
                        if (!forwarded && view.isAttachedToWindow &&
                            source.lifecycle.currentState == Lifecycle.State.RESUMED
                        ) {
                            forwarded = true
                            source.lifecycle.removeObserver(this)
                            onFinish(route)
                        }
                    }
                }
            })
            view
        }
    }
}
