package app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.advanced

import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsContract
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsContract.Effect
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsViewModel
import android.content.Context
import android.view.View
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import org.koin.mp.KoinPlatform
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountSettingsHost
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountViewModel

@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
internal fun AdvancedFetchingMailSettingsScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    viewModelStoreOwner: ViewModelStoreOwner,
    accountId: AccountId,
    onBack: () -> Unit,
    viewModel: FetchingMailSettingsContract.ViewModel = nativeAccountViewModel<FetchingMailSettingsViewModel>(viewModelStoreOwner, "AdvancedFetchingMailSettingsScreen", accountId),
    provider: SettingViewProvider = KoinPlatform.getKoin().get(),
    builder: FetchingMailSettingsContract.SettingsBuilder = KoinPlatform.getKoin().get(),
): View {
    return nativeAccountSettingsHost(
        context = context,
        lifecycleOwner = lifecycleOwner,
        viewModel = viewModel,
        onEffect = { effect ->
        when (effect) {
            is Effect.NavigateBack -> {
                onBack()
            }

            else -> {
                Unit
            }
        }

        },
    ) { state, dispatch, existingView ->
        AdvancedFetchingMailSettingsContent(
        context = context,
        existingView = existingView,
        state = state,
        onEvent = { dispatch(it) },
        provider = provider,
        builder = builder,
    )
    }
}
