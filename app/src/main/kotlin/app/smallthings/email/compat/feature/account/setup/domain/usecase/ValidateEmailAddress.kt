package app.smallthings.email.compat.feature.account.setup.domain.usecase

import app.smallthings.email.compat.feature.account.setup.domain.DomainContract.UseCase
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.common.mail.AccountMailboxResult
import app.smallthings.email.core.common.mail.MailboxNative
import app.smallthings.email.core.common.mail.toEmailAddressOrNull
import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.ValidationSuccess

/**
 * Validate an email address that the user wants to add to an account.
 *
 * This only allows a subset of all valid email addresses. We currently don't support international email addresses
 * and don't allow quoted local parts, or email addresses exceeding length restrictions.
 *
 * Note: Do NOT use this to validate recipients in incoming or outgoing messages. Use [String.toEmailAddressOrNull]
 * instead.
 */
class ValidateEmailAddress : UseCase.ValidateEmailAddress {

    override fun execute(emailAddress: String): ValidationOutcome = when (MailboxNative.validateAccount(emailAddress)) {
        AccountMailboxResult.Valid -> ValidationSuccess
        AccountMailboxResult.Blank -> Outcome.Failure(ValidateEmailAddressError.EmptyEmailAddress)
        AccountMailboxResult.NotAllowed -> Outcome.Failure(ValidateEmailAddressError.NotAllowed)
        AccountMailboxResult.InvalidOrUnsupported -> Outcome.Failure(ValidateEmailAddressError.InvalidOrNotSupported)
        AccountMailboxResult.Invalid -> Outcome.Failure(ValidateEmailAddressError.InvalidEmailAddress)
    }

    sealed interface ValidateEmailAddressError : ValidationError {
        data object EmptyEmailAddress : ValidateEmailAddressError
        data object NotAllowed : ValidateEmailAddressError
        data object InvalidOrNotSupported : ValidateEmailAddressError
        data object InvalidEmailAddress : ValidateEmailAddressError
    }
}
