package app.smallthings.email.compat.feature.account.setup.navigation

import android.content.Context
import android.os.Bundle
import android.view.View
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.savedstate.SavedStateRegistryOwner
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsScreen
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsScreen
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.server.validation.ui.IncomingServerValidationViewModel
import app.smallthings.email.compat.feature.account.server.validation.ui.OutgoingServerValidationViewModel
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationScreen
import app.smallthings.email.compat.feature.account.setup.domain.AccountSetupPolicy
import app.smallthings.email.compat.feature.account.setup.domain.SetupAction
import app.smallthings.email.compat.feature.account.setup.domain.SetupEvent
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryScreen
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryViewModel
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountScreen
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountViewModel
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsScreen
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsViewModel
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsScreen
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsViewModel
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersScreen
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersViewModel
import app.smallthings.email.core.common.provider.BrandNameProvider
import app.smallthings.email.core.ui.navigation.NativeNavigationHost
import app.smallthings.email.core.ui.navigation.NativeRouteRegistry
import app.smallthings.email.core.ui.navigation.NativeRouteScope
import org.koin.core.context.GlobalContext

const val NESTED_NAVIGATION_AUTO_CONFIG = "autoconfig"
private const val INCOMING_CONFIG = "incoming-server/config"
const val NESTED_NAVIGATION_INCOMING_SERVER_VALIDATION = "incoming-server/validation"
private const val OUTGOING_CONFIG = "outgoing-server/config"
private const val OUTGOING_VALIDATION = "outgoing-server/validation"
private const val SPECIAL_FOLDERS = "special-folders"
private const val DISPLAY_OPTIONS = "display-options"
private const val SYNC_OPTIONS = "sync-options"
private const val CREATE_ACCOUNT = "create-account"
private const val SAVED_STATE_KEY = "email.account.setup"

// Strings are saved by NativeNavigationHost. Wire IDs only index this adapter.
private val setupRoutes = arrayOf(
    null, NESTED_NAVIGATION_AUTO_CONFIG, INCOMING_CONFIG, NESTED_NAVIGATION_INCOMING_SERVER_VALIDATION,
    OUTGOING_CONFIG, OUTGOING_VALIDATION, SPECIAL_FOLDERS, DISPLAY_OPTIONS, SYNC_OPTIONS, CREATE_ACCOUNT,
)

internal class SetupNavigator(
    var automatic: Boolean,
    var specialFolders: Boolean,
    private val navigate: (String, String?) -> Unit,
    private val pop: () -> Boolean,
    private val onBack: () -> Unit,
    private val onFinish: (AccountSetupRoute) -> Unit,
) {
    fun startRoute(startWithValidation: Boolean): String =
        checkNotNull(setupRoutes[AccountSetupPolicy.action(SetupEvent.Start, startWithValidation, false).destination])

    fun dispatch(event: SetupEvent, accountId: String? = null) {
        val action = AccountSetupPolicy.action(event, automatic, specialFolders)
        when (action.destination) {
            SetupAction.FINISH -> onFinish(AccountSetupRoute.AccountSetup(checkNotNull(accountId)))
            SetupAction.EXIT -> onBack()
            SetupAction.BACK -> if (!pop()) onBack()
            else -> navigate(checkNotNull(setupRoutes[action.destination]), setupRoutes[action.anchor])
        }
    }
}

private class SetupRetention : ViewModel() {
    var mounted = false
}

fun AccountSetupNavHost(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    onBack: () -> Unit,
    onFinish: (AccountSetupRoute) -> Unit,
    skipToIncomingValidation: Boolean = false,
): View {
    val savedState = (lifecycleOwner as? SavedStateRegistryOwner)?.savedStateRegistry
    val savedSetup = savedState?.consumeRestoredStateForKey(SAVED_STATE_KEY)
    val retention = (lifecycleOwner as? ViewModelStoreOwner)?.let { owner ->
        val factory = viewModelFactory { initializer { SetupRetention() } }
        ViewModelProvider(owner, factory)[SetupRetention::class.java]
    }
    // A saved route stack can outlive the in-memory credentials. Only a retained setup owner can resume it.
    val restored = savedSetup?.takeIf { retention?.mounted == true }
    val startWithValidation = skipToIncomingValidation && (savedSetup == null || restored != null)
    retention?.mounted = true
    lateinit var host: NativeNavigationHost
    val navigation = SetupNavigator(
        automatic = restored?.getBoolean("automatic") ?: startWithValidation,
        specialFolders = restored?.getBoolean("specialFolders") ?: false,
        navigate = { target, anchor -> host.navigate(target, popUpTo = anchor) },
        pop = { host.popBackStack() },
        onBack = onBack, onFinish = onFinish,
    )
    val brand = GlobalContext.get().get<BrandNameProvider>()
    val routes = NativeRouteRegistry()
    val back = { navigation.dispatch(SetupEvent.ScreenBack) }

    routes.register(NESTED_NAVIGATION_AUTO_CONFIG) { scope ->
        AccountAutoDiscoveryScreen(
            context = scope.context, lifecycleOwner = scope.lifecycleOwner,
            onNext = { result ->
                navigation.automatic = result.isAutomaticConfig
                navigation.specialFolders = result.incomingProtocolType == IncomingProtocolType.IMAP
                navigation.dispatch(SetupEvent.DiscoveryResult)
            },
            onBack = { navigation.dispatch(SetupEvent.DiscoveryBack) },
            viewModel = scope.setupViewModel<AccountAutoDiscoveryViewModel>(),
            brandNameProvider = brand,
        )
    }
    routes.register(INCOMING_CONFIG) { scope ->
        IncomingServerSettingsScreen(
            context = scope.context, lifecycleOwner = scope.lifecycleOwner,
            onNext = { state ->
                navigation.specialFolders = state.protocolType == IncomingProtocolType.IMAP
                navigation.dispatch(SetupEvent.IncomingEdited)
            },
            onBack = back, viewModel = scope.setupViewModel<IncomingServerSettingsViewModel>(),
        )
    }
    routes.register(NESTED_NAVIGATION_INCOMING_SERVER_VALIDATION) { scope ->
        ServerValidationScreen(
            context = scope.context, lifecycleOwner = scope.lifecycleOwner,
            onNext = { navigation.dispatch(SetupEvent.IncomingValidated) },
            onBack = back, viewModel = scope.setupViewModel<IncomingServerValidationViewModel>(),
            brandNameProvider = brand,
        )
    }
    routes.register(OUTGOING_CONFIG) { scope ->
        OutgoingServerSettingsScreen(
            context = scope.context, lifecycleOwner = scope.lifecycleOwner,
            onNext = { navigation.dispatch(SetupEvent.OutgoingEdited) },
            onBack = back, viewModel = scope.setupViewModel<OutgoingServerSettingsViewModel>(),
        )
    }
    routes.register(OUTGOING_VALIDATION) { scope ->
        ServerValidationScreen(
            context = scope.context, lifecycleOwner = scope.lifecycleOwner,
            onNext = { navigation.dispatch(SetupEvent.OutgoingValidated) },
            onBack = back, viewModel = scope.setupViewModel<OutgoingServerValidationViewModel>(),
            brandNameProvider = brand,
        )
    }
    routes.register(SPECIAL_FOLDERS) { scope ->
        SpecialFoldersScreen(
            context = scope.context, lifecycleOwner = scope.lifecycleOwner,
            onNext = { manual -> navigation.dispatch(if (manual) SetupEvent.FoldersEdited else SetupEvent.FoldersDetected) },
            onBack = back, viewModel = scope.setupViewModel<SpecialFoldersViewModel>(), brandNameProvider = brand,
        )
    }
    routes.register(DISPLAY_OPTIONS) { scope ->
        DisplayOptionsScreen(
            context = scope.context, lifecycleOwner = scope.lifecycleOwner,
            onNext = { navigation.dispatch(SetupEvent.DisplayAccepted) },
            onBack = back, viewModel = scope.setupViewModel<DisplayOptionsViewModel>(), brandNameProvider = brand,
        )
    }
    routes.register(SYNC_OPTIONS) { scope ->
        SyncOptionsScreen(
            context = scope.context, lifecycleOwner = scope.lifecycleOwner,
            onNext = { navigation.dispatch(SetupEvent.SyncAccepted) },
            onBack = back, viewModel = scope.setupViewModel<SyncOptionsViewModel>(), brandNameProvider = brand,
        )
    }
    routes.register(CREATE_ACCOUNT) { scope ->
        CreateAccountScreen(
            context = scope.context, lifecycleOwner = scope.lifecycleOwner,
            onNext = { id -> navigation.dispatch(SetupEvent.AccountCreated, id.toString()) },
            onBack = back, viewModel = scope.setupViewModel<CreateAccountViewModel>(), brandNameProvider = brand,
        )
    }
    host = NativeNavigationHost(
        context = context, registry = routes, parentLifecycleOwner = lifecycleOwner,
        startRoute = navigation.startRoute(startWithValidation),
        onFinish = onBack, restoredState = restored?.getBundle("navigation"),
    )
    savedState?.unregisterSavedStateProvider(SAVED_STATE_KEY)
    savedState?.registerSavedStateProvider(SAVED_STATE_KEY) {
        Bundle().apply {
            putBoolean("automatic", navigation.automatic)
            putBoolean("specialFolders", navigation.specialFolders)
            putBundle("navigation", host.saveState())
        }
    }
    return host
}

@Suppress("UNCHECKED_CAST")
private inline fun <reified T : ViewModel> NativeRouteScope.setupViewModel(): T {
    val factory = object : ViewModelProvider.Factory {
        override fun <V : ViewModel> create(modelClass: Class<V>): V = GlobalContext.get().get<T>() as V
    }
    return ViewModelProvider(viewModelStoreOwner, factory)[T::class.java]
}
