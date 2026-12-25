package app.smallthings.email.compat.feature.account.setup.domain.usecase

import app.smallthings.email.compat.autodiscovery.api.AuthenticationType
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryService
import app.smallthings.email.compat.autodiscovery.api.ImapServerSettings
import app.smallthings.email.compat.autodiscovery.api.SmtpServerSettings
import app.smallthings.email.compat.autodiscovery.demo.DemoServerSettings
import app.smallthings.email.compat.feature.account.setup.domain.AccountSetupPolicy
import app.smallthings.email.compat.feature.account.setup.domain.DomainContract
import app.smallthings.email.compat.feature.account.setup.domain.ProviderPlan
import app.smallthings.email.compat.feature.account.setup.domain.usecase.ValidateEmailSignature.ValidateEmailSignatureError.BlankEmailSignature
import app.smallthings.email.core.common.mail.toUserEmailAddress
import app.smallthings.email.core.common.oauth.OAuthConfigurationProvider
import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.ValidationSuccess
import net.thunderbird.components.core.outcome.Outcome

internal class GetAutoDiscovery(
    private val service: AutoDiscoveryService,
    private val oauthProvider: OAuthConfigurationProvider,
) : DomainContract.UseCase.GetAutoDiscovery {
    override suspend fun execute(emailAddress: String): AutoDiscoveryResult {
        val email = emailAddress.toUserEmailAddress()

        val result = service.discover(email)

        return if (result is AutoDiscoveryResult.Settings) {
            if (result.incomingServerSettings is DemoServerSettings) {
                return result
            } else {
                validateOAuthSupport(result)
            }
        } else {
            result
        }
    }

    private fun validateOAuthSupport(settings: AutoDiscoveryResult.Settings): AutoDiscoveryResult {
        val incoming = settings.incomingServerSettings as? ImapServerSettings
            ?: return AutoDiscoveryResult.NoUsableSettingsFound
        val outgoing = settings.outgoingServerSettings as? SmtpServerSettings
            ?: return AutoDiscoveryResult.NoUsableSettingsFound
        val plan = AccountSetupPolicy.providerPlan(
            incoming.authenticationTypes, incoming.hostname.value,
            outgoing.authenticationTypes, outgoing.hostname.value, oauthProvider,
        )
        return when (plan) {
            ProviderPlan.Unusable -> AutoDiscoveryResult.NoUsableSettingsFound
            ProviderPlan.Preserve -> settings
            ProviderPlan.StripIncomingOAuth -> settings.copy(incomingServerSettings = incoming.withoutOAuth())
            ProviderPlan.StripOutgoingOAuth -> settings.copy(outgoingServerSettings = outgoing.withoutOAuth())
            ProviderPlan.StripBothOAuth -> settings.copy(
                incomingServerSettings = incoming.withoutOAuth(), outgoingServerSettings = outgoing.withoutOAuth(),
            )
        }
    }

    private fun ImapServerSettings.withoutOAuth() =
        copy(authenticationTypes = authenticationTypes.withoutOAuth())

    private fun SmtpServerSettings.withoutOAuth() =
        copy(authenticationTypes = authenticationTypes.withoutOAuth())

    // A filtered offer cannot exceed its source. Ten retains ArrayList's usual initial capacity for long offers.
    private fun List<AuthenticationType>.withoutOAuth(): List<AuthenticationType> =
        filterTo(ArrayList(minOf(size, 10))) { it != AuthenticationType.OAuth2 }
}

internal class ValidateAccountName : DomainContract.UseCase.ValidateAccountName {
    override fun execute(accountName: String): ValidationOutcome {
        return when {
            accountName.isEmpty() -> ValidationSuccess
            accountName.isBlank() -> Outcome.Failure(ValidateAccountNameError.BlankAccountName)
            else -> ValidationSuccess
        }
    }

    sealed interface ValidateAccountNameError : ValidationError {
        data object BlankAccountName : ValidateAccountNameError
    }
}

internal class ValidateDisplayName : DomainContract.UseCase.ValidateDisplayName {

    override fun execute(displayName: String): ValidationOutcome {
        return when {
            displayName.isBlank() -> Outcome.Failure(ValidateDisplayNameError.EmptyDisplayName)
            else -> ValidationSuccess
        }
    }

    sealed interface ValidateDisplayNameError : ValidationError {
        data object EmptyDisplayName : ValidateDisplayNameError
    }
}

// TODO check signature for input validity
internal class ValidateEmailSignature : DomainContract.UseCase.ValidateEmailSignature {

    override fun execute(emailSignature: String): ValidationOutcome {
        return when {
            emailSignature.isEmpty() -> ValidationSuccess
            emailSignature.isBlank() -> Outcome.Failure(error = BlankEmailSignature)
            else -> ValidationSuccess
        }
    }

    sealed interface ValidateEmailSignatureError : ValidationError {
        data object BlankEmailSignature : ValidateEmailSignatureError
    }
}
