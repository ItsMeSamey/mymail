package app.smallthings.email.compat.feature.launcher

import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import app.smallthings.email.compat.feature.account.edit.navigation.AccountEditRoute
import app.smallthings.email.compat.feature.account.setup.navigation.AccountSetupRoute
import app.smallthings.email.compat.feature.onboarding.main.navigation.OnboardingRoute
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.api.AccountSettingsRoute
import app.smallthings.email.feature.debug.settings.navigation.SecretDebugSettingsRoute

sealed class FeatureLauncherTarget(
    val deepLinkUri: Uri,
    val flags: Int? = null,
) {
    data class AccountEditIncomingSettings(val accountId: AccountId) : FeatureLauncherTarget(
        deepLinkUri = AccountEditRoute.IncomingServerSettings(accountId.toString()).route().toUri(),
    )

    data class AccountClientIdentity(val accountId: AccountId) : FeatureLauncherTarget(
        deepLinkUri = AccountEditRoute.ClientIdentity(accountId.toString()).route().toUri(),
    )

    data class AccountEditOutgoingSettings(val accountId: AccountId) : FeatureLauncherTarget(
        deepLinkUri = AccountEditRoute.OutgoingServerSettings(accountId.toString()).route().toUri(),
    )

    data object AccountSetup : FeatureLauncherTarget(
        deepLinkUri = AccountSetupRoute.AccountSetup.BASE_PATH.toUri(),
    )

    data class AccountSettings(val accountId: AccountId) : FeatureLauncherTarget(
        deepLinkUri = AccountSettingsRoute.GeneralSettings(accountId.toString()).route().toUri(),
    )

    data class AccountReadingMailSettings(val accountId: AccountId) : FeatureLauncherTarget(
        deepLinkUri = AccountSettingsRoute.ReadingMailSettings(accountId.toString()).route().toUri(),
    )

    data class AccountSyncAndNotifications(val accountId: AccountId) : FeatureLauncherTarget(
        deepLinkUri = AccountSettingsRoute.SyncAndNotificationSettings(accountId.toString()).route().toUri(),
    )

    data class AccountFetchingMailSettings(val accountId: AccountId) : FeatureLauncherTarget(
        deepLinkUri = AccountSettingsRoute.FetchingMailSettings(accountId.toString()).route().toUri(),
    )

    data class AccountSendingMailSettings(val accountId: AccountId) : FeatureLauncherTarget(
        deepLinkUri = AccountSettingsRoute.SendingMailSettings(accountId.toString()).route().toUri(),
    )

    data class AccountCompositionSettings(val accountUuid: String) : FeatureLauncherTarget(
        deepLinkUri = AccountSettingsRoute.CompositionSettings(accountUuid).route().toUri(),
    )

    data class AccountManageIdentities(val accountUuid: String) : FeatureLauncherTarget(
        deepLinkUri = AccountSettingsRoute.ManageIdentities(accountUuid).route().toUri(),
    )

    data class AccountAdvancedFetchingMailSettings(val accountId: AccountId) : FeatureLauncherTarget(
        deepLinkUri = AccountSettingsRoute.AdvancedFetchingMailSettings(accountId.toString()).route().toUri(),
    )

    data class AccountSearchSettings(val accountId: AccountId) : FeatureLauncherTarget(
        deepLinkUri = AccountSettingsRoute.SearchSettings(accountId.toString()).route().toUri(),
    )

    data object Onboarding : FeatureLauncherTarget(
        deepLinkUri = OnboardingRoute.Onboarding.BASE_PATH.toUri(),
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK,
    )

    data object SecretDebugSettingsNotification : FeatureLauncherTarget(
        deepLinkUri = SecretDebugSettingsRoute(tab = SecretDebugSettingsRoute.Tab.Notification).route().toUri(),
    )

    data object SecretDebugSettingsFeatureFlag : FeatureLauncherTarget(
        deepLinkUri = SecretDebugSettingsRoute(tab = SecretDebugSettingsRoute.Tab.FeatureFlag).route().toUri(),
    )

}
