package app.smallthings.email.compat.feature.onboarding.main.navigation

import kotlinx.serialization.Serializable
import app.smallthings.email.core.ui.navigation.Route

sealed interface OnboardingRoute : Route {

    @Serializable
    data class Onboarding(
        val accountId: String? = null,
    ) : OnboardingRoute {
        override val basePath: String = BASE_PATH

        override fun route(): String = basePath

        companion object {
            const val BASE_PATH = ONBOARDING_BASE_PATH
        }
    }

    companion object {
        const val ONBOARDING_BASE_PATH = "app://onboarding"
    }
}
