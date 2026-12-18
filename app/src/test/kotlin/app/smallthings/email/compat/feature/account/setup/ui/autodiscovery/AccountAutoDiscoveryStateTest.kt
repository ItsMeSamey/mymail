package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.ConfigStep
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.State
import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.core.validation.input.BooleanInputField
import app.smallthings.email.core.validation.input.StringInputField
import org.junit.Test

class AccountAutoDiscoveryStateTest {

    @Test
    fun `should set default values`() {
        val state = State()

        assertThat(state).isEqualTo(
            State(
                configStep = ConfigStep.EMAIL_ADDRESS,
                emailAddress = StringInputField(),
                password = StringInputField(),
                autoDiscoverySettings = null,
                configurationApproved = BooleanInputField(),
                error = null,
                isLoading = false,
            ),
        )
    }
}
