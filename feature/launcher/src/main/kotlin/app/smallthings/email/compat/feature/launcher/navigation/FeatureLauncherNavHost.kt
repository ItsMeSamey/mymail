package app.smallthings.email.compat.feature.launcher.navigation

import android.content.Context
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.compat.feature.account.edit.navigation.AccountEditNavigation
import app.smallthings.email.compat.feature.account.setup.navigation.AccountSetupNavigation
import app.smallthings.email.compat.feature.account.setup.navigation.AccountSetupRoute
import app.smallthings.email.compat.feature.launcher.FeatureLauncherExternalContract.AccountManageIdentitiesLauncher
import app.smallthings.email.compat.feature.launcher.FeatureLauncherExternalContract.AccountSetupCompositionLauncher
import app.smallthings.email.compat.feature.launcher.FeatureLauncherExternalContract.MessageListLauncher
import app.smallthings.email.compat.feature.onboarding.main.navigation.OnboardingNavigation
import app.smallthings.email.compat.feature.onboarding.main.navigation.OnboardingRoute
import app.smallthings.email.compat.feature.settings.import.ui.SettingsImportAction
import app.smallthings.email.compat.feature.settings.import.ui.SettingsImportScreen
import app.smallthings.email.core.ui.navigation.NativeNavigationHost
import app.smallthings.email.core.ui.navigation.NativeRouteRegistry
import app.smallthings.email.feature.account.settings.api.AccountSettingsNavigation
import app.smallthings.email.feature.account.settings.api.AccountSettingsRoute
import app.smallthings.email.feature.debug.settings.navigation.SecretDebugSettingsNavigation
import app.smallthings.email.feature.debug.settings.navigation.SecretDebugSettingsRoute
import org.koin.core.context.GlobalContext

private const val QR_IMPORT = "app://launcher/import-qr"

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
    koin.get<OnboardingNavigation>().registerRoutes(routes, back) { route ->
        when (route) {
            is OnboardingRoute.Onboarding -> openMessages(route.accountId)
        }
    }
    koin.get<AccountSetupNavigation>().registerRoutes(routes, back) { route ->
        when (route) {
            is AccountSetupRoute.AccountSetup -> openMessages(route.accountId)
            AccountSetupRoute.ScanQrCode -> host.navigate(QR_IMPORT)
        }
    }
    routes.register(QR_IMPORT) {
        SettingsImportScreen(activity, SettingsImportAction.ScanQrCode, { openMessages(null) }, back)
    }
    koin.get<AccountEditNavigation>().registerRoutes(routes, back) { activity.finish() }
    koin.get<AccountSettingsNavigation>().registerRoutes(routes, back) { route ->
        when (route) {
            is AccountSettingsRoute.CompositionSettings -> {
                koin.get<AccountSetupCompositionLauncher>().launch(activity, route.accountId)
                activity.finish()
            }
            is AccountSettingsRoute.ManageIdentities -> {
                koin.get<AccountManageIdentitiesLauncher>().launch(activity, route.accountId)
                activity.finish()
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
    val startRoute = activity.intent.data?.toString() ?: OnboardingRoute.Onboarding().route()
    if (!areLauncherRoutesAvailable(routes, startRoute, restoredState)) return null

    host = NativeNavigationHost(
        context = context,
        registry = routes,
        parentLifecycleOwner = activity,
        startRoute = startRoute,
        onFinish = { activity.finish() },
        restoredState = restoredState,
    )
    return host
}
