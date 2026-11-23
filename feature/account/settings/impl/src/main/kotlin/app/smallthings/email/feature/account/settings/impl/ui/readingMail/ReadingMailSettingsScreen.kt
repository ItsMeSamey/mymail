package app.smallthings.email.feature.account.settings.impl.ui.readingMail

import android.app.Activity
import androidx.activity.ComponentActivity
import app.smallthings.email.core.common.provider.AppNameProvider
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.impl.ui.readingMail.ReadingMailSettingsContract.SettingsBuilder
import android.content.Context
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountActivity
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
    appNameProvider: AppNameProvider = KoinPlatform.getKoin().get(),
): View {
    val activity = context.nativeAccountActivity()
    return nativeAccountSettingsHost(
        context = context,
        lifecycleOwner = lifecycleOwner,
        viewModel = viewModel,
        onEffect = { effect ->

        onBack()

        },
    ) { state, dispatch, existingView ->
        ReadingMailSettingsContent(
        context = context,
        existingView = existingView,
        state = state,
        onEvent = { dispatch(it) },
        provider = provider,
        builder = builder,
        appNameProvider = appNameProvider,
        onAccountRemove = {
            activity.setResult(Activity.RESULT_OK)
            activity.finish()
        },
    )
    }
}
