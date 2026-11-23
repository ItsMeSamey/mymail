package app.smallthings.email.core.validation

import net.thunderbird.components.core.outcome.Outcome

/**
 * Represents the result of a validation operation.
 */
typealias ValidationOutcome = Outcome<Unit, ValidationError>
