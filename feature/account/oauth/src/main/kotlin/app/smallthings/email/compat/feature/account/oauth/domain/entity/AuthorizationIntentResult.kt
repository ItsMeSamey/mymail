package app.smallthings.email.compat.feature.account.oauth.domain.entity

import android.content.Intent

sealed interface AuthorizationIntentResult {
    object NotSupported : AuthorizationIntentResult
    object BrowserNotAvailable : AuthorizationIntentResult

    data class Success(
        val intent: Intent,
    ) : AuthorizationIntentResult
}
