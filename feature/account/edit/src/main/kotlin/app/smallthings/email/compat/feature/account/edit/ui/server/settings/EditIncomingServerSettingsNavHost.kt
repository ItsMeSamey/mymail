package app.smallthings.email.compat.feature.account.edit.ui.server.settings

import android.content.Context
import android.view.View
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import app.smallthings.email.compat.feature.account.edit.navigation.AccountEditRoute

/** Native entry point for editing the incoming server without a composition or a nested NavHost. */
fun EditIncomingServerSettingsNavHost(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    accountUuid: String,
    onFinish: (AccountEditRoute) -> Unit,
    onBack: () -> Unit,
    viewModelStoreOwner: ViewModelStoreOwner = context.requireViewModelStoreOwner(lifecycleOwner),
    clientIdentityOnly: Boolean = false,
): View = EditServerSettingsView(
    context = context,
    lifecycleOwner = lifecycleOwner,
    viewModelStoreOwner = viewModelStoreOwner,
    accountUuid = accountUuid,
    incoming = true,
    clientIdentityOnly = clientIdentityOnly,
    onFinish = {
        onFinish(if (clientIdentityOnly) AccountEditRoute.ClientIdentity(accountUuid) else AccountEditRoute.IncomingServerSettings(accountUuid))
    },
    onBack = onBack,
)
