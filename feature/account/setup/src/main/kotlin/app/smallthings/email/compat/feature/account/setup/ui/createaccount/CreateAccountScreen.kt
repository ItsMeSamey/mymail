package app.smallthings.email.compat.feature.account.setup.ui.createaccount

import android.content.Context
import android.view.View
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.compat.feature.account.setup.R
import app.smallthings.email.compat.feature.account.setup.ui.NativeSetupScreen
import app.smallthings.email.compat.feature.account.setup.ui.observeSetup
import app.smallthings.email.compat.feature.account.setup.ui.setupBack
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountContract.ViewModel
import app.smallthings.email.core.common.provider.BrandNameProvider
import app.smallthings.email.feature.account.AccountId

internal fun CreateAccountScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    onNext: (AccountId) -> Unit,
    onBack: () -> Unit,
    viewModel: ViewModel,
    brandNameProvider: BrandNameProvider,
): View {
    val screen = NativeSetupScreen(context, brandNameProvider.brandName,
        onBack = { viewModel.event(Event.OnBackClicked) }, onNext = null)
    val status = screen.status()
    screen.setupBack(lifecycleOwner) {
        if (viewModel.state.value.error != null) viewModel.event(Event.OnBackClicked)
    }
    screen.retireWith(lifecycleOwner)
    screen.observeSetup(lifecycleOwner, viewModel, effect = {
        when (it) {
            Effect.NavigateBack -> onBack()
            is Effect.NavigateNext -> onNext(it.accountId)
        }
    }, render = {
        screen.setBackEnabled(it.error != null)
        status.bind(it.isLoading, context.getString(when {
            it.error != null -> R.string.account_setup_create_account_error
            it.isLoading -> R.string.account_setup_create_account_creating
            else -> R.string.account_setup_create_account_created
        }), error = it.error != null)
    }, initialize = { viewModel.event(Event.CreateAccount) })
    return screen
}
