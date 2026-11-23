package app.smallthings.email.feature.account.settings.impl.ui.syncAndNotifications

import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import app.smallthings.email.legacy.ui.managefolders.ManageFoldersActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsFragment
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.impl.ui.syncAndNotifications.SyncAndNotificationSettingsContract.Effect
import android.content.Context
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountActivity
import android.view.View
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import org.koin.mp.KoinPlatform
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountSettingsHost
import app.smallthings.email.feature.account.settings.impl.ui.nativeAccountViewModel

@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
internal fun SyncAndNotificationsScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    viewModelStoreOwner: ViewModelStoreOwner,
    accountId: AccountId,
    onBack: () -> Unit,
    viewModel: SyncAndNotificationSettingsViewModel = nativeAccountViewModel(viewModelStoreOwner, "SyncAndNotificationsScreen", accountId),
    provider: SettingViewProvider = KoinPlatform.getKoin().get(),
    builder: SyncAndNotificationSettingsContract.SettingsBuilder = KoinPlatform.getKoin().get(),
): View {
    val activity = context.nativeAccountActivity()
    val activityContext = activity
    return nativeAccountSettingsHost(
        context = context,
        lifecycleOwner = lifecycleOwner,
        viewModel = viewModel,
        onEffect = { effect ->
        when (effect) {
            is Effect.NavigateBack -> {
                onBack()
            }

            is Effect.NavigateToNotificationStyle -> {
                AccountSettingsActivity.start(
                    context = context,
                    accountUuid = accountId.value.toString(),
                    startScreenKey = AccountSettingsFragment.PREFERENCE_NOTIFICATION_STYLE,
                )
            }

            is Effect.NavigateToFolderSyncAndPush -> {
                ManageFoldersActivity.launch(
                    requireNotNull(activityContext) {
                        "Can't initialize ManageFoldersActivity. The activityContext was null."
                    },
                    accountId,
                )
            }

            is Effect.NavigateToFetchingAndDataLimits -> {
                FeatureLauncherActivity.launch(
                    context = context,
                    target = FeatureLauncherTarget.AccountFetchingMailSettings(
                        accountId = accountId,
                    ),
                )
            }
        }

        },
    ) { state, dispatch, existingView ->
        SyncAndNotificationSettingsContent(
        context = context,
        existingView = existingView,
        state = state,
        onEvent = { dispatch(it) },
        provider = provider,
        builder = builder,
    )
    }
}
