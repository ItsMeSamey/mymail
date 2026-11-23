package app.smallthings.email.compat.feature.account.setup.ui.options.display

import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.State
import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.core.validation.input.StringInputField
import org.junit.Test

class DisplayOptionsStateTest {

    @Test
    fun `should set default values`() {
        val state = State()

        assertThat(state).isEqualTo(
            State(
                accountName = StringInputField(),
                displayName = StringInputField(),
                emailSignature = StringInputField(),
            ),
        )
    }
}
