package app.smallthings.email.compat.feature.account.setup.ui.options.display

import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.State
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.ViewModel
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.core.validation.input.StringInputField
import assertk.assertThat
import assertk.assertions.isEqualTo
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

class FakeDisplayOptionsViewModel(
    initialState: State = State(),
) : BaseViewModel<State, Event, Effect>(initialState), ViewModel {

    val events = mutableListOf<Event>()

    override fun event(event: Event) {
        events.add(event)
    }

    fun effect(effect: Effect) {
        emitEffect(effect)
    }
}
