package app.smallthings.email.compat.feature.account.server.settings.domain.usecase

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerSettingsDomainContract.UseCase
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.common.net.HostNameUtils
import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.ValidationSuccess

internal class ValidateServer : UseCase.ValidateServer {

    override fun execute(server: String): ValidationOutcome {
        if (server.isBlank()) {
            return Outcome.Failure(ValidateServerError.EmptyServer)
        }

        return validateHostnameOrIpAddress(server)
    }

    private fun validateHostnameOrIpAddress(server: String): ValidationOutcome {
        val isLegalHostNameOrIP = HostNameUtils.isLegalHostNameOrIP(server) != null

        return if (isLegalHostNameOrIP) {
            ValidationSuccess
        } else {
            Outcome.Failure(ValidateServerError.InvalidHostnameOrIpAddress)
        }
    }

    sealed interface ValidateServerError : ValidationError {
        data object EmptyServer : ValidateServerError
        data object InvalidHostnameOrIpAddress : ValidateServerError
    }
}
