package app.smallthings.email.compat.feature.launcher.navigation

import android.content.Context
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.compat.feature.account.edit.navigation.AccountEditRoute.ClientIdentity
import app.smallthings.email.compat.feature.account.edit.navigation.AccountEditRoute.IncomingServerSettings
import app.smallthings.email.compat.feature.account.edit.navigation.AccountEditRoute.OutgoingServerSettings
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.EditServerSettingsView
import app.smallthings.email.compat.feature.account.setup.navigation.AccountSetupNavHost
import app.smallthings.email.compat.feature.account.setup.navigation.AccountSetupRoute
import app.smallthings.email.compat.feature.launcher.FeatureLauncherExternalContract.AccountManageIdentitiesLauncher
import app.smallthings.email.compat.feature.launcher.FeatureLauncherExternalContract.AccountSetupCompositionLauncher
import app.smallthings.email.compat.feature.launcher.FeatureLauncherExternalContract.MessageListLauncher
import app.smallthings.email.compat.feature.onboarding.main.navigation.OnboardingNavHost
import app.smallthings.email.compat.feature.onboarding.main.navigation.OnboardingRoute
import app.smallthings.email.core.ui.navigation.NativeNavigationHost
import app.smallthings.email.core.ui.navigation.NativeRouteRegistry
import app.smallthings.email.feature.account.settings.api.AccountSettingsNavigation
import app.smallthings.email.feature.account.settings.api.AccountSettingsRoute
import app.smallthings.email.feature.debug.settings.navigation.SecretDebugSettingsNavigation
import app.smallthings.email.feature.debug.settings.navigation.SecretDebugSettingsRoute
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import org.koin.core.context.GlobalContext

fun FeatureLauncherNavHost(
    activity: FragmentActivity,
    context: Context,
    restoredState: Bundle? = null,
): NativeNavigationHost? {
    val koin = GlobalContext.get()
    val routes = NativeRouteRegistry()
    val messages = koin.get<MessageListLauncher>()
    lateinit var host: NativeNavigationHost
    val back = { if (!host.popBackStack()) activity.finish() }
    fun openMessages(accountId: String?) {
        messages.launch(accountId)
        activity.finish()
    }
    routes.register(OnboardingRoute.Onboarding.BASE_PATH) { scope ->
        OnboardingNavHost(scope.context, scope.lifecycleOwner, onFinish = ::openMessages, onBack = back)
    }
    routes.register(AccountSetupRoute.AccountSetup.BASE_PATH) { scope ->
        AccountSetupNavHost(scope.context, scope.lifecycleOwner, onBack = back, onFinish = ::openMessages)
    }
    val editRoutes = arrayOf(IncomingServerSettings.BASE_PATH, ClientIdentity.BASE_PATH, OutgoingServerSettings.BASE_PATH)
    for (basePath in editRoutes) {
        routes.register(basePath, listOf("accountId")) { scope ->
            EditServerSettingsView(
                context = scope.context,
                lifecycleOwner = scope.lifecycleOwner,
                viewModelStoreOwner = scope.viewModelStoreOwner,
                accountUuid = requireNotNull(scope.arguments.getString("accountId")),
                incoming = basePath != OutgoingServerSettings.BASE_PATH,
                clientIdentityOnly = basePath == ClientIdentity.BASE_PATH,
                onFinish = activity::finish,
                onBack = back,
            )
        }
    }
    koin.get<AccountSettingsNavigation>().registerRoutes(routes, back) { route ->
        if (activity.isFinishing) return@registerRoutes
        when (route) {
            is AccountSettingsRoute.CompositionSettings -> {
                koin.get<AccountSetupCompositionLauncher>().launch(activity, route.accountId)
                activity.finish()
            }
            is AccountSettingsRoute.ManageIdentities -> {
                koin.get<AccountManageIdentitiesLauncher>().launch(activity, route.accountId)
                activity.finish()
            }
            is AccountSettingsRoute.GeneralSettings -> {
                AccountSettingsActivity.start(activity, route.accountId)
                back()
            }
            else -> back()
        }
    }
    koin.get<SecretDebugSettingsNavigation>().registerRoutes(routes, back) { route ->
        when (route.tab) {
            SecretDebugSettingsRoute.Tab.Notification -> back()
            SecretDebugSettingsRoute.Tab.FeatureFlag -> openMessages(null)
        }
    }
    val startRoute = activity.intent.data?.toString() ?: OnboardingRoute.Onboarding.BASE_PATH
    if (!areLauncherRoutesAvailable(routes, startRoute, restoredState)) return null

    host = NativeNavigationHost(
        context = context,
        registry = routes,
        parentLifecycleOwner = activity,
        startRoute = startRoute,
        onFinish = { activity.finish() },
        restoredState = restoredState,
        systemHandlesRootBack = true,
    )
    return host
}
