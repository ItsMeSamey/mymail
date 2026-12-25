package app.smallthings.email.core.validation

import net.thunderbird.components.core.outcome.Outcome

val ValidationSuccess: ValidationOutcome
    get() = Outcome.Success(Unit)

/**
 * Represents a validation error.
 */
interface ValidationError

/**
 * Represents the result of a validation operation.
 */
typealias ValidationOutcome = Outcome<Unit, ValidationError>
