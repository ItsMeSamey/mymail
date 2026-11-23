package app.smallthings.email.compat.feature.account.edit.ui.server.settings

import android.content.Context
import android.view.View
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import app.smallthings.email.compat.feature.account.edit.navigation.AccountEditRoute

/** Native entry point for editing the outgoing server without a composition or a nested NavHost. */
fun EditOutgoingServerSettingsNavHost(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    accountUuid: String,
    onFinish: (AccountEditRoute) -> Unit,
    onBack: () -> Unit,
    viewModelStoreOwner: ViewModelStoreOwner = context.requireViewModelStoreOwner(lifecycleOwner),
): View = EditServerSettingsView(
    context = context,
    lifecycleOwner = lifecycleOwner,
    viewModelStoreOwner = viewModelStoreOwner,
    accountUuid = accountUuid,
    incoming = false,
    onFinish = { onFinish(AccountEditRoute.OutgoingServerSettings(accountUuid)) },
    onBack = onBack,
)
