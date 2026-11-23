package app.smallthings.email.compat.feature.account.oauth.domain.usecase

import app.smallthings.email.compat.feature.account.oauth.domain.AccountOAuthDomainContract
import app.smallthings.email.compat.feature.account.oauth.domain.AccountOAuthDomainContract.UseCase.GetOAuthRequestIntent
import app.smallthings.email.compat.feature.account.oauth.domain.entity.AuthorizationIntentResult
import app.smallthings.email.legacy.mail.store.imap.ClientIdPresets
import app.smallthings.email.core.common.oauth.OAuthConfigurationProvider
import app.smallthings.email.core.preference.clientid.ClientIdPreferenceManager

internal class GetOAuthRequestIntent(
    private val repository: AccountOAuthDomainContract.AuthorizationRepository,
    private val configurationProvider: OAuthConfigurationProvider,
    private val clientIdPreferenceManager: ClientIdPreferenceManager? = null,
) : GetOAuthRequestIntent {
    override fun execute(hostname: String, emailAddress: String): AuthorizationIntentResult =
        execute(hostname, emailAddress, null, null, null)

    override fun execute(
        hostname: String,
        emailAddress: String,
        perAccountPresetKey: String?,
        customOauthClientId: String?,
        customOauthRedirectUri: String?,
    ): AuthorizationIntentResult {
        val base = configurationProvider.getConfiguration(hostname)
            ?: return AuthorizationIntentResult.NotSupported
        val globalKey = clientIdPreferenceManager?.getConfig()?.presetKey
            ?: ClientIdPresets.EMAIL_MOBILE.key
        val key = perAccountPresetKey?.takeIf { it.isNotEmpty() && it != ClientIdPresets.DEFAULT_KEY } ?: globalKey
        val configuration = OAuthProfileResolver.resolve(base, key, customOauthClientId, customOauthRedirectUri)
            ?: return AuthorizationIntentResult.NotSupported
        return repository.getAuthorizationRequestIntent(configuration, emailAddress)
    }
}
