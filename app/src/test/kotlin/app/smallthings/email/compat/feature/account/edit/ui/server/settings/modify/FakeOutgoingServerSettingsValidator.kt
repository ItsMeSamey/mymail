package app.smallthings.email.compat.feature.account.edit.ui.server.settings.modify

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormValidation
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.ValidationSuccess

class FakeOutgoingServerSettingsValidator(
    private val serverAnswer: ValidationOutcome = ValidationSuccess,
    private val portAnswer: ValidationOutcome = ValidationSuccess,
    private val usernameAnswer: ValidationOutcome = ValidationSuccess,
    private val passwordAnswer: ValidationOutcome = ValidationSuccess,
) : OutgoingServerSettingsContract.Validator {
    override fun validate(state: OutgoingServerSettingsContract.State) = ServerFormValidation(
        serverAnswer, portAnswer, usernameAnswer, passwordAnswer,
    )
}
