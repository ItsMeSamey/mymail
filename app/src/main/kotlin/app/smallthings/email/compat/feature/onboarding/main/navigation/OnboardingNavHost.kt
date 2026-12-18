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
import app.smallthings.email.compat.feature.onboarding.Onboarding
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
private val destinations = arrayOf(
    NESTED_NAVIGATION_ROUTE_WELCOME, ACCOUNT_SETUP, SETTINGS_IMPORT, NESTED_NAVIGATION_ROUTE_PERMISSIONS,
)

fun OnboardingNavHost(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    onFinish: (String?) -> Unit,
    onBack: () -> Unit,
): View {
    val activity = context.findActivity()
    val savedState = (lifecycleOwner as? SavedStateRegistryOwner)?.savedStateRegistry
    val restored = savedState?.consumeRestoredStateForKey(SAVED_STATE_KEY)
    var accountUuid = restored?.getString("accountUuid")
    val routes = NativeRouteRegistry()
    val koin = GlobalContext.get()
    lateinit var host: NativeNavigationHost
    fun permissions() {
        val plan = Onboarding.Configured()
        host.navigate(destinations[plan and 3], destinations[plan ushr 2 and 3], inclusive = plan and 16 != 0)
    }

    routes.register(NESTED_NAVIGATION_ROUTE_WELCOME) { scope ->
        WelcomeScreen(
            context = scope.context,
            onStartClick = { scope.navigate(destinations[Onboarding.NewAccount()]) },
            onImportClick = { scope.navigate(destinations[Onboarding.Import()]) },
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
            onBack = scope::back,
            onFinish = { accountId ->
                accountUuid = accountId
                permissions()
            },
        )
    }
    routes.register(SETTINGS_IMPORT) { scope ->
        SettingsImportScreen(activity, ::permissions, scope::back)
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
            onNext = { onFinish(accountUuid) },
        )
    }
    host = NativeNavigationHost(
        context, routes, lifecycleOwner, destinations[Onboarding.Start()], onBack,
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
