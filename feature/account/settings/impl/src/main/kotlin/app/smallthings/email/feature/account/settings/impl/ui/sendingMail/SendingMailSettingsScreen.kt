package app.smallthings.email.feature.account.settings.impl.ui.sendingMail

import android.app.Activity
import androidx.activity.ComponentActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import kotlin.uuid.ExperimentalUuidApi
import app.smallthings.email.core.common.provider.AppNameProvider
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.impl.ui.sendingMail.SendingMailSettingContract.Effect
import android.content.Context
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountActivity
import android.view.View
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import org.koin.mp.KoinPlatform
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountSettingsHost
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountViewModel

@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
internal fun SendingMailSettingsScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    viewModelStoreOwner: ViewModelStoreOwner,
    accountId: AccountId,
    onBack: () -> Unit,
    viewModel: SendingMailSettingContract.ViewModel = nativeAccountViewModel<SendingMailSettingsViewModel>(viewModelStoreOwner, "SendingMailSettingsScreen", accountId),
    provider: SettingViewProvider = KoinPlatform.getKoin().get(),
    builder: SendingMailSettingContract.SettingsBuilder = KoinPlatform.getKoin().get(),
    appNameProvider: AppNameProvider = KoinPlatform.getKoin().get(),
): View {
    val activity = context.nativeAccountActivity()
    return nativeAccountSettingsHost(
        context = context,
        lifecycleOwner = lifecycleOwner,
        viewModel = viewModel,
        onEffect = { effect ->
        when (effect) {
            is Effect.NavigateBack -> {
                onBack()
            }

            is Effect.NavigateToCompositionDefaults -> {
                FeatureLauncherActivity.launch(
                    context = context,
                    target = FeatureLauncherTarget.AccountCompositionSettings(accountUuid = "${accountId.value}"),
                )
            }

            is Effect.NavigateToManageIdentities -> {
                FeatureLauncherActivity.launch(
                    context = context,
                    target = FeatureLauncherTarget.AccountManageIdentities(accountUuid = "${accountId.value}"),
                )
            }

            is Effect.NavigateToOutGoingServerSettings -> {
                FeatureLauncherActivity.launch(
                    context = context,
                    target = FeatureLauncherTarget.AccountEditOutgoingSettings(accountId = accountId),
                )
            }
        }

        },
    ) { state, dispatch, existingView ->
        SendingMailSettingsContent(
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
