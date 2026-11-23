package app.smallthings.email.compat.feature.account.setup.ui.options.display

import android.content.Context
import android.text.InputType
import android.view.View
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.compat.feature.account.setup.R
import app.smallthings.email.compat.feature.account.setup.ui.NativeSetupScreen
import app.smallthings.email.compat.feature.account.setup.ui.observeSetup
import app.smallthings.email.compat.feature.account.setup.ui.setupBack
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.ViewModel
import app.smallthings.email.core.common.provider.BrandNameProvider

internal fun DisplayOptionsScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    onNext: () -> Unit,
    onBack: () -> Unit,
    viewModel: ViewModel,
    brandNameProvider: BrandNameProvider,
): View {
    val screen = NativeSetupScreen(context, brandNameProvider.brandName,
        onBack = { viewModel.event(Event.OnBackClicked) },
        onNext = { viewModel.event(Event.OnNextClicked) }, scrollHeader = true)
    screen.section(context.getString(R.string.account_setup_options_section_display_options))
    val accountName = screen.field(context.getString(R.string.account_setup_options_account_name_label)) {
        viewModel.event(Event.OnAccountNameChanged(it))
    }
    val displayName = screen.field(context.getString(R.string.account_setup_options_your_name_label),
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME) {
        viewModel.event(Event.OnDisplayNameChanged(it))
    }
    val signature = screen.field(context.getString(R.string.account_setup_options_email_signature_label),
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, multiline = true) {
        viewModel.event(Event.OnEmailSignatureChanged(it))
    }
    screen.setupBack(lifecycleOwner) { viewModel.event(Event.OnBackClicked) }
    screen.retireWith(lifecycleOwner)
    screen.observeSetup(lifecycleOwner, viewModel, effect = {
        when (it) {
            Effect.NavigateBack -> onBack()
            Effect.NavigateNext -> onNext()
        }
    }, render = {
        accountName.bind(it.accountName.value, it.accountName.error?.toResourceString(context.resources))
        displayName.bind(it.displayName.value, it.displayName.error?.toResourceString(context.resources))
        signature.bind(it.emailSignature.value, it.emailSignature.error?.toResourceString(context.resources))
    }, initialize = { viewModel.event(Event.LoadAccountState) })
    return screen
}
