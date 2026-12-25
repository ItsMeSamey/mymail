package app.smallthings.email.feature.account.settings.api

import android.view.View
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import app.smallthings.email.core.ui.navigation.Navigation
import app.smallthings.email.core.ui.navigation.Route
import app.smallthings.email.feature.account.AccountId
import kotlinx.serialization.Serializable

enum class AvatarEditorTarget {
    COLOR,
    CURRENT,
    MONOGRAM,
    ICON,
    IMAGE,
}

interface AccountAvatarEditor {
    fun attach(
        anchor: View,
        lifecycleOwner: LifecycleOwner,
        viewModelStoreOwner: ViewModelStoreOwner,
        accountId: AccountId,
    ): (AvatarEditorTarget) -> Unit
}

interface AccountSettingsNavigation : Navigation<AccountSettingsRoute>

sealed interface AccountSettingsRoute : Route {

    @Serializable
    data class GeneralSettings(val accountId: String) : AccountSettingsRoute {
        override val basePath: String = BASE_PATH

        override fun route(): String = "$basePath/$accountId"

        companion object {
            const val BASE_PATH = "$ACCOUNT_SETTINGS_BASE_PATH/general"
        }
    }

    @Serializable
    data class ReadingMailSettings(val accountId: String) : AccountSettingsRoute {
        override val basePath: String = BASE_PATH

        override fun route(): String = "$basePath/$accountId"

        companion object {
            const val BASE_PATH = "$ACCOUNT_SETTINGS_BASE_PATH/reading_mail"
        }
    }

    @Serializable
    data class SyncAndNotificationSettings(val accountId: String) : AccountSettingsRoute {
        override val basePath: String = BASE_PATH

        override fun route(): String = "$basePath/$accountId"

        companion object {
            const val BASE_PATH = "$ACCOUNT_SETTINGS_BASE_PATH/sync_and_notifications"
        }
    }

    @Serializable
    data class FetchingMailSettings(val accountId: String) : AccountSettingsRoute {
        override val basePath: String = BASE_PATH

        override fun route(): String = "$basePath/$accountId"

        companion object {
            const val BASE_PATH = "$ACCOUNT_SETTINGS_BASE_PATH/fetching_mail"
        }
    }

    @Serializable
    data class SendingMailSettings(val accountId: String) : AccountSettingsRoute {
        override val basePath: String = BASE_PATH

        override fun route(): String = "$basePath/$accountId"

        companion object {
            const val BASE_PATH = "$ACCOUNT_SETTINGS_BASE_PATH/sending_mail"
        }
    }

    @Serializable
    data class CompositionSettings(val accountId: String) : AccountSettingsRoute {
        override val basePath: String = BASE_PATH

        override fun route(): String = "$basePath/$accountId"

        companion object {
            const val BASE_PATH = "$ACCOUNT_SETTINGS_BASE_PATH/sending_mail/composition"
        }
    }

    @Serializable
    data class ManageIdentities(val accountId: String) : AccountSettingsRoute {
        override val basePath: String = BASE_PATH

        override fun route(): String = "$basePath/$accountId"

        companion object {
            const val BASE_PATH = "$ACCOUNT_SETTINGS_BASE_PATH/sending_mail/manage_identities"
        }
    }

    @Serializable
    data class AdvancedFetchingMailSettings(val accountId: String) : AccountSettingsRoute {
        override val basePath: String = BASE_PATH

        override fun route(): String = "$basePath/$accountId"

        companion object {
            const val BASE_PATH = "$ACCOUNT_SETTINGS_BASE_PATH/fetching_mail/advanced"
        }
    }

    @Serializable
    data class SearchSettings(val accountId: String) : AccountSettingsRoute {
        override val basePath: String = BASE_PATH

        override fun route(): String = "$basePath/$accountId"

        companion object {
            const val BASE_PATH = "$ACCOUNT_SETTINGS_BASE_PATH/search"
        }
    }

    companion object {
        const val ACCOUNT_SETTINGS_BASE_PATH = "app://account/settings"
    }
}

interface BackgroundAccountRemover {
    fun removeAccountAsync(accountId: AccountId)

    /** Resume an observed removal without marking the current occupant of this UUID. */
    fun resumeAccountRemovalAsync(accountId: AccountId, removalId: String?)
}
