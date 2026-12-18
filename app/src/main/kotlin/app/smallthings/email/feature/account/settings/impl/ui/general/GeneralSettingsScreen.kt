package app.smallthings.email.feature.account.settings.impl.ui.general

import android.content.Context
import android.view.View
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.api.AccountAvatarEditor
import app.smallthings.email.feature.account.settings.api.AvatarEditorTarget
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountSettingsHost
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountViewModel
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.Effect
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.SettingsBuilder
import org.koin.mp.KoinPlatform

internal fun GeneralSettingsScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    viewModelStoreOwner: ViewModelStoreOwner,
    accountId: AccountId,
    onBack: () -> Unit,
    viewModel: GeneralSettingsContract.ViewModel = nativeAccountViewModel<GeneralSettingsViewModel>(viewModelStoreOwner, "GeneralSettingsScreen", accountId),
    provider: SettingViewProvider = KoinPlatform.getKoin().get(),
    builder: SettingsBuilder = KoinPlatform.getKoin().get(),
    avatarEditor: AccountAvatarEditor? = null,
): View {
    var openAvatarEditor: ((AvatarEditorTarget) -> Unit)? = null
    return nativeAccountSettingsHost(
        context = context,
        lifecycleOwner = lifecycleOwner,
        viewModel = viewModel,
        onEffect = { effect ->
            when (effect) {
                is Effect.NavigateBack -> onBack()
                is Effect.OpenAvatarImagePicker -> openAvatarEditor?.invoke(AvatarEditorTarget.IMAGE)
            }
        },
    ) { state, dispatch, existingView ->
        GeneralSettingsContent(
            context = context,
            existingView = existingView,
            accountId = accountId,
            state = state,
            onEvent = dispatch,
            provider = provider,
            builder = builder,
            onOpenAvatarEditor = { target -> openAvatarEditor?.invoke(target) },
        )
    }.also { host ->
        openAvatarEditor = avatarEditor?.attach(host, lifecycleOwner, viewModelStoreOwner, accountId)
    }
}
