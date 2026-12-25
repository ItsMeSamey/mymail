package app.smallthings.email.feature.account.settings.impl.ui.readingMail

import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.impl.ui.readingMail.ReadingMailSettingsContract.SettingsBuilder
import android.content.Context
import android.view.View
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import org.koin.mp.KoinPlatform
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountSettingsHost
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountViewModel

@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
internal fun ReadingMailSettingsScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    viewModelStoreOwner: ViewModelStoreOwner,
    accountId: AccountId,
    onBack: () -> Unit,
    viewModel: ReadingMailSettingsContract.ViewModel = nativeAccountViewModel<ReadingMailSettingsViewModel>(viewModelStoreOwner, "ReadingMailSettingsScreen", accountId),
    provider: SettingViewProvider = KoinPlatform.getKoin().get(),
    builder: SettingsBuilder = KoinPlatform.getKoin().get(),
): View = nativeAccountSettingsHost(context, lifecycleOwner, viewModel, onEffect = { onBack() }) { state, dispatch, existing ->
    ReadingMailSettingsContent(context, state, { dispatch(it) }, provider, builder, existing)
}
