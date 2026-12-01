package app.smallthings.email.compat.feature.account.setup.navigation

import kotlinx.serialization.Serializable
import app.smallthings.email.core.ui.navigation.Route

sealed interface AccountSetupRoute : Route {

    @Serializable
    data class AccountSetup(
        val accountId: String? = null,
    ) : AccountSetupRoute {
        override val basePath: String = BASE_PATH

        override fun route(): String = basePath

        companion object {
            const val BASE_PATH = ACCOUNT_SETUP_BASE_PATH
        }
    }

    data object ScanQrCode : AccountSetupRoute {
        override val basePath: String = ACCOUNT_SETUP_BASE_PATH
        override fun route(): String = "$basePath/scan-qr-code"
    }

    companion object {
        const val ACCOUNT_SETUP_BASE_PATH = "app://account/setup"
    }
}
