package app.smallthings.email.compat.feature.account.edit.ui.server.settings.modify

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormValidation
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.ValidationSuccess

class FakeIncomingServerSettingsValidator(
    private val serverAnswer: ValidationOutcome = ValidationSuccess,
    private val portAnswer: ValidationOutcome = ValidationSuccess,
    private val usernameAnswer: ValidationOutcome = ValidationSuccess,
    private val passwordAnswer: ValidationOutcome = ValidationSuccess,
    private val imapPrefixAnswer: ValidationOutcome = ValidationSuccess,
) : IncomingServerSettingsContract.Validator {
    override fun validate(state: IncomingServerSettingsContract.State) = ServerFormValidation(
        serverAnswer, portAnswer, usernameAnswer, passwordAnswer, imapPrefixAnswer,
    )
}
