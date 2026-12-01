package app.smallthings.email.feature.account.settings.impl.ui.search

import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.feature.account.AccountId
import android.content.Context
import android.view.View
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import org.koin.mp.KoinPlatform
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountSettingsHost
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountViewModel

@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
internal fun SearchSettingsScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    viewModelStoreOwner: ViewModelStoreOwner,
    accountId: AccountId,
    onBack: () -> Unit,
    viewModel: SearchSettingsContract.ViewModel = nativeAccountViewModel<SearchSettingsViewModel>(viewModelStoreOwner, "SearchSettingsScreen", accountId),
    provider: SettingViewProvider = KoinPlatform.getKoin().get(),
    builder: SearchSettingsContract.SettingsBuilder = KoinPlatform.getKoin().get(),
): View {
    return nativeAccountSettingsHost(
        context = context,
        lifecycleOwner = lifecycleOwner,
        viewModel = viewModel,
        onEffect = { effect ->

        onBack()

        },
    ) { state, dispatch, existingView ->
        SearchSettingContent(
        context = context,
        existingView = existingView,
        state = state,
        onEvent = { dispatch(it) },
        provider = provider,
        builder = builder,
    )
    }
}
