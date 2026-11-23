package app.smallthings.email.feature.account.settings.impl.ui.general

import androidx.activity.result.contract.ActivityResultContracts
import com.eygraber.uri.toKmpUri
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsFragment
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.Effect
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.Event
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.SettingsBuilder
import android.content.Context
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountActivity
import android.view.View
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import org.koin.mp.KoinPlatform
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountSettingsHost
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountViewModel
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver

@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
internal fun GeneralSettingsScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    viewModelStoreOwner: ViewModelStoreOwner,
    accountId: AccountId,
    onBack: () -> Unit,
    viewModel: GeneralSettingsContract.ViewModel = nativeAccountViewModel<GeneralSettingsViewModel>(viewModelStoreOwner, "GeneralSettingsScreen", accountId),
    provider: SettingViewProvider = KoinPlatform.getKoin().get(),
    builder: SettingsBuilder = KoinPlatform.getKoin().get(),
): View {
    val activity = context.nativeAccountActivity() as ComponentActivity
    val imagePicker = activity.activityResultRegistry.register(
        "account-avatar-" + accountId.value,
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) viewModel.event(Event.OnAvatarImagePicked(uri.toKmpUri()))
    }
    lifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) { imagePicker.unregister() }
    })
    return nativeAccountSettingsHost(
        context = context,
        lifecycleOwner = lifecycleOwner,
        viewModel = viewModel,
        onEffect = { effect ->
        when (effect) {
            is Effect.NavigateBack -> onBack()

            is Effect.OpenAvatarImagePicker -> {
                imagePicker.launch(arrayOf("image/jpeg", "image/png"))
            }

            is Effect.OpenManageFolders -> {
                AccountSettingsActivity.start(
                    context = context,
                    accountUuid = accountId.value.toString(),
                    startScreenKey = AccountSettingsFragment.PREFERENCE_FOLDERS,
                )
            }
        }

        },
    ) { state, dispatch, existingView ->
        GeneralSettingsContent(
        context = context,
        existingView = existingView,
        accountId = accountId,
        state = state,
        onEvent = { dispatch(it) },
        provider = provider,
        builder = builder,
    )
    }
}
