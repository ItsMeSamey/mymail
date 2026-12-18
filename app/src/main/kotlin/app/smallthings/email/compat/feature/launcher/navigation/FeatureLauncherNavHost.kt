package app.smallthings.email.compat.feature.launcher.navigation

import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.compat.feature.account.edit.navigation.AccountEditRoute.ClientIdentity
import app.smallthings.email.compat.feature.account.edit.navigation.AccountEditRoute.IncomingServerSettings
import app.smallthings.email.compat.feature.account.edit.navigation.AccountEditRoute.OutgoingServerSettings
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.EditServerSettingsView
import app.smallthings.email.compat.feature.account.setup.navigation.AccountSetupNavHost
import app.smallthings.email.compat.feature.launcher.ACCOUNT_SETUP_URI
import app.smallthings.email.compat.feature.launcher.ONBOARDING_URI
import app.smallthings.email.compat.feature.launcher.FeatureLauncherExternalContract.AccountManageIdentitiesLauncher
import app.smallthings.email.compat.feature.launcher.FeatureLauncherExternalContract.AccountSetupCompositionLauncher
import app.smallthings.email.compat.feature.onboarding.main.navigation.OnboardingNavHost
import app.smallthings.email.core.ui.navigation.NativeNavigationHost
import app.smallthings.email.core.ui.navigation.NativeRouteRegistry
import app.smallthings.email.feature.account.settings.api.AccountSettingsNavigation
import app.smallthings.email.feature.account.settings.api.AccountSettingsRoute
import app.smallthings.email.feature.debug.settings.navigation.SecretDebugSettingsNavigation
import app.smallthings.email.feature.debug.settings.navigation.SecretDebugSettingsRoute
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import org.koin.core.context.GlobalContext

fun FeatureLauncherNavHost(
    activity: FragmentActivity,
    restoredState: Bundle? = null,
): NativeNavigationHost? {
    val koin = GlobalContext.get()
    val routes = NativeRouteRegistry()
    lateinit var host: NativeNavigationHost
    val back = { if (!host.popBackStack()) activity.finish() }
    fun openMessages(accountId: String?) {
        val context = activity.application
        if (accountId != null) {
            MessageHomeActivity.launch(context, accountId)
        } else {
            MessageHomeActivity.launch(context)
        }
        activity.finish()
    }
    routes.register(ONBOARDING_URI) { scope ->
        OnboardingNavHost(scope.context, scope.lifecycleOwner, onFinish = ::openMessages, onBack = back)
    }
    routes.register(ACCOUNT_SETUP_URI) { scope ->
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
    val startRoute = activity.intent.data?.toString() ?: ONBOARDING_URI
    if (!areLauncherRoutesAvailable(routes, startRoute, restoredState)) return null

    host = NativeNavigationHost(
        context = activity,
        registry = routes,
        parentLifecycleOwner = activity,
        startRoute = startRoute,
        onFinish = { activity.finish() },
        restoredState = restoredState,
        systemHandlesRootBack = true,
    )
    return host
}
