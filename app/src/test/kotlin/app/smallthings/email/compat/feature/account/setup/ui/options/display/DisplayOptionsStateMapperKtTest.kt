package app.smallthings.email.compat.feature.account.setup.ui.options.display

import app.smallthings.email.compat.feature.account.common.domain.entity.AccountDisplayOptions
import app.smallthings.email.compat.feature.account.setup.AccountSetupExternalContract
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.Validator
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.ValidationSuccess
import app.smallthings.email.core.validation.input.StringInputField
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import org.junit.Test

class DisplayOptionsStateMapperKtTest {

    @Test
    fun `should map state to account options`() {
        val state = DisplayOptionsContract.State(
            accountName = StringInputField("accountName"),
            displayName = StringInputField("displayName"),
            emailSignature = StringInputField("emailSignature"),
        )

        val result = state.toAccountDisplayOptions()

        assertThat(result).isEqualTo(
            AccountDisplayOptions(
                accountName = "accountName",
                displayName = "displayName",
                emailSignature = "emailSignature",
            ),
        )
    }

    @Test
    fun `empty signature should map to null`() {
        val state = DisplayOptionsContract.State(emailSignature = StringInputField(""))

        val result = state.toAccountDisplayOptions()

        assertThat(result.emailSignature).isNull()
    }
}

class FakeAccountOwnerNameProvider : AccountSetupExternalContract.AccountOwnerNameProvider {
    var ownerName: String? = null

    override suspend fun getOwnerName(): String? {
        return ownerName
    }
}

internal class FakeDisplayOptionsValidator(
    private val accountNameAnswer: ValidationOutcome = ValidationSuccess,
    private val displayNameAnswer: ValidationOutcome = ValidationSuccess,
    private val emailSignatureAnswer: ValidationOutcome = ValidationSuccess,
) : Validator {
    override fun validateAccountName(accountName: String): ValidationOutcome = accountNameAnswer
    override fun validateDisplayName(displayName: String): ValidationOutcome = displayNameAnswer
    override fun validateEmailSignature(emailSignature: String): ValidationOutcome = emailSignatureAnswer
}
