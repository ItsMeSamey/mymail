package app.smallthings.email.compat.feature.onboarding.main.navigation

import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.view.View
import androidx.core.os.BundleCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.savedstate.SavedStateRegistryOwner
import app.smallthings.email.compat.feature.account.setup.navigation.AccountSetupNavHost
import app.smallthings.email.compat.feature.account.setup.navigation.AccountSetupRoute
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsScreen
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsViewModel
import app.smallthings.email.compat.feature.onboarding.welcome.ui.WelcomeScreen
import app.smallthings.email.compat.feature.settings.import.ui.SettingsImportScreen
import app.smallthings.email.core.common.provider.AppNameProvider
import app.smallthings.email.core.common.provider.BrandNameProvider
import app.smallthings.email.core.ui.navigation.NativeNavigationHost
import app.smallthings.email.core.ui.navigation.NativeRouteRegistry
import org.koin.core.context.GlobalContext

const val NESTED_NAVIGATION_ROUTE_WELCOME = "welcome"
const val NESTED_NAVIGATION_ROUTE_PERMISSIONS = "permissions"
private const val ACCOUNT_SETUP = "account-setup"
private const val SETTINGS_IMPORT = "settings-import"
private const val SAVED_STATE_KEY = "email.onboarding"

fun OnboardingNavHost(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    onFinish: (OnboardingRoute) -> Unit,
    onBack: () -> Unit,
): View {
    val activity = context.findActivity()
    val savedState = (lifecycleOwner as? SavedStateRegistryOwner)?.savedStateRegistry
    val restored = savedState?.consumeRestoredStateForKey(SAVED_STATE_KEY)
    var accountUuid = restored?.getString("accountUuid")
    val routes = NativeRouteRegistry()
    val koin = GlobalContext.get()
    lateinit var host: NativeNavigationHost
    val back = { if (!host.popBackStack()) onBack() }
    fun permissions() = host.navigate(
        NESTED_NAVIGATION_ROUTE_PERMISSIONS,
        popUpTo = NESTED_NAVIGATION_ROUTE_WELCOME,
        inclusive = true,
    )

    routes.register(NESTED_NAVIGATION_ROUTE_WELCOME) { scope ->
        WelcomeScreen(
            context = scope.context,
            onStartClick = { host.navigate(ACCOUNT_SETUP) },
            onImportClick = { host.navigate(SETTINGS_IMPORT) },
            appNameProvider = koin.get<AppNameProvider>(),
        ).also { welcome ->
            scope.lifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    (welcome as? AutoCloseable)?.close()
                }
            })
        }
    }
    routes.register(ACCOUNT_SETUP) { scope ->
        AccountSetupNavHost(
            context = scope.context,
            lifecycleOwner = scope.lifecycleOwner,
            onBack = back,
            onFinish = { route ->
                when (route) {
                    is AccountSetupRoute.AccountSetup -> {
                        accountUuid = route.accountId
                        permissions()
                    }
                }
            },
        )
    }
    routes.register(SETTINGS_IMPORT) {
        SettingsImportScreen(activity, ::permissions, back)
    }
    routes.register(NESTED_NAVIGATION_ROUTE_PERMISSIONS) { scope ->
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = koin.get<PermissionsViewModel>() as T
        }
        PermissionsScreen(
            context = scope.context,
            lifecycleOwner = scope.lifecycleOwner,
            viewModel = ViewModelProvider(scope.viewModelStoreOwner, factory)[PermissionsViewModel::class.java],
            brandNameProvider = koin.get<BrandNameProvider>(),
            onNext = { onFinish(OnboardingRoute.Onboarding(accountUuid)) },
        )
    }
    host = NativeNavigationHost(
        context, routes, lifecycleOwner, NESTED_NAVIGATION_ROUTE_WELCOME, onBack,
        restoredState = restored?.getBundle("navigation")?.let { restoreOnboardingRoutes(it, routes) },
    )
    savedState?.unregisterSavedStateProvider(SAVED_STATE_KEY)
    savedState?.registerSavedStateProvider(SAVED_STATE_KEY) {
        Bundle().apply {
            putString("accountUuid", accountUuid)
            putBundle("navigation", host.saveState())
        }
    }
    return host
}

internal fun restoreOnboardingRoutes(state: Bundle, routes: NativeRouteRegistry): Bundle {
    val entries = BundleCompat.getParcelableArrayList(state, "entries", Bundle::class.java) ?: return state
    val available = entries.takeWhile { it.getString("route")?.let(routes::canResolve) == true }
    return if (available.size == entries.size) state else Bundle(state).apply {
        putParcelableArrayList("entries", ArrayList(available))
    }
}

private fun Context.findActivity(): FragmentActivity {
    var current = this
    while (current is ContextWrapper) {
        if (current is FragmentActivity) return current
        current = current.baseContext
    }
    error("Onboarding requires a FragmentActivity")
}
