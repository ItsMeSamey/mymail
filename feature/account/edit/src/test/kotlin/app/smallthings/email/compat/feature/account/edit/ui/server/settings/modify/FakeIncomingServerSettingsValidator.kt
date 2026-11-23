package app.smallthings.email.compat.feature.account.edit.ui.server.settings.modify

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
    override fun validateServer(server: String): ValidationOutcome = serverAnswer
    override fun validatePort(port: Long?): ValidationOutcome = portAnswer
    override fun validateUsername(username: String): ValidationOutcome = usernameAnswer
    override fun validatePassword(password: String): ValidationOutcome = passwordAnswer
    override fun validateImapPrefix(imapPrefix: String): ValidationOutcome = imapPrefixAnswer
}
