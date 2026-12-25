package app.smallthings.email.compat.feature.launcher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.core.net.toUri
import app.smallthings.email.compat.feature.account.edit.navigation.AccountEditRoute
import app.smallthings.email.compat.feature.launcher.navigation.FeatureLauncherNavHost
import app.smallthings.email.compat.feature.launcher.ui.installLauncherInsets
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.api.AccountSettingsRoute
import app.smallthings.email.feature.debug.settings.navigation.SecretDebugSettingsRoute
import app.smallthings.email.legacy.ui.base.BaseActivity

internal const val ONBOARDING_URI = "app://onboarding"
internal const val ACCOUNT_SETUP_URI = "app://account/setup"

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
        deepLinkUri = ACCOUNT_SETUP_URI.toUri(),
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
        deepLinkUri = ONBOARDING_URI.toUri(),
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK,
    )

    data object SecretDebugSettingsNotification : FeatureLauncherTarget(
        deepLinkUri = SecretDebugSettingsRoute(tab = SecretDebugSettingsRoute.Tab.Notification).route().toUri(),
    )

    data object SecretDebugSettingsFeatureFlag : FeatureLauncherTarget(
        deepLinkUri = SecretDebugSettingsRoute(tab = SecretDebugSettingsRoute.Tab.FeatureFlag).route().toUri(),
    )

}

class FeatureLauncherActivity : BaseActivity() {

    private lateinit var navigationHost: app.smallthings.email.core.ui.navigation.NativeNavigationHost

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val host = FeatureLauncherNavHost(this, savedInstanceState?.getBundle("email.navigation"))
        if (host == null) {
            finish()
            return
        }
        navigationHost = host
        navigationHost.installLauncherInsets()
        setContentView(navigationHost)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::navigationHost.isInitialized) {
            outState.putBundle("email.navigation", navigationHost.saveState())
        }
        super.onSaveInstanceState(outState)
    }

    companion object {
        internal const val EXTRA_INITIAL_CLIENT_PROFILE = "initialClientProfile"

        internal fun reviewClientProfile(context: Context, target: FeatureLauncherTarget.AccountClientIdentity, profile: String) {
            context.startActivity(getIntent(context, target).putExtra(EXTRA_INITIAL_CLIENT_PROFILE, profile))
        }

        @JvmStatic
        fun launch(context: Context, target: FeatureLauncherTarget) {
            val intent = getIntent(context, target)
            context.startActivity(intent)
        }

        @JvmStatic
        fun launch(context: Context, target: FeatureLauncherTarget, launcher: ActivityResultLauncher<Intent>) {
            val intent = getIntent(context, target)
            launcher.launch(intent)
        }

        @JvmStatic
        fun getIntent(context: Context, target: FeatureLauncherTarget): Intent {
            return Intent(context, FeatureLauncherActivity::class.java).apply {
                data = target.deepLinkUri
                if (target.flags != null) {
                    flags = target.flags
                }
            }
        }
    }
}

/**
 * Contract defining the external functionality of the feature launcher to be provided by the host application.
 */
interface FeatureLauncherExternalContract {
    fun interface AccountSetupCompositionLauncher {
        fun launch(activity: ComponentActivity, accountUuid: String)
    }

    fun interface AccountManageIdentitiesLauncher {
        fun launch(activity: ComponentActivity, accountUuid: String)
    }
}
