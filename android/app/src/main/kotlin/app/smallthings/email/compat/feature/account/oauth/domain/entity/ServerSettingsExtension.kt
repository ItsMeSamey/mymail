package app.smallthings.email.compat.feature.account.oauth.domain.entity

import android.content.Intent
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ServerSettings

fun ServerSettings?.isOAuth() = this?.authenticationType == AuthType.XOAUTH2

sealed interface AuthorizationIntentResult {
    object NotSupported : AuthorizationIntentResult
    object BrowserNotAvailable : AuthorizationIntentResult

    data class Success(
        val intent: Intent,
    ) : AuthorizationIntentResult
}

sealed interface AuthorizationResult {

    data class Success(
        val state: AuthorizationState,
    ) : AuthorizationResult

    data class Failure(
        val error: Exception,
    ) : AuthorizationResult

    object BrowserNotAvailable : AuthorizationResult

    object Canceled : AuthorizationResult
}

sealed interface OAuthResult {
    val attemptId: String
    data class Success(
        val authorizationState: AuthorizationState,
        override val attemptId: String,
    ) : OAuthResult

    data class Failure(override val attemptId: String) : OAuthResult
}
