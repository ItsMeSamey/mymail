package app.smallthings.email.compat.feature.account.server.settings.domain.usecase

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerSettingsDomainContract.UseCase
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.core.validation.ValidationOutcome

internal class ValidateImapPrefix : UseCase.ValidateImapPrefix {

    override fun execute(imapPrefix: String): ValidationOutcome {
        return when {
            imapPrefix.isEmpty() -> Outcome.Success(Unit)
            imapPrefix.isBlank() -> Outcome.Failure(ValidateImapPrefixError.BlankImapPrefix)
            else -> Outcome.Success(Unit)
        }
    }

    sealed interface ValidateImapPrefixError : ValidationError {
        data object BlankImapPrefix : ValidateImapPrefixError
    }
}
