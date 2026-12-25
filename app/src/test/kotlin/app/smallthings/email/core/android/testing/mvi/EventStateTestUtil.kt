package app.smallthings.email.core.android.testing.mvi

import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import assertk.assertThat
import assertk.assertions.isEqualTo

/**
 * Tests that the state of the [viewModel] changes as expected when the [event] is sent.
 */
suspend inline fun <reified STATE, EVENT, EFFECT> MviContext.eventStateTest(
    viewModel: UnidirectionalViewModel<STATE, EVENT, EFFECT>,
    initialState: STATE,
    event: EVENT,
    expectedState: STATE,
) {
    val turbines = turbinesWithInitialStateCheck(viewModel, initialState)

    viewModel.event(event)

    assertThat(turbines.stateTurbine.awaitItem()).isEqualTo(expectedState)
}

/**
 * Base class for providing fake MVI ViewModels for testing.
 *
 * This class provides a way to capture events and emit effects on a fake ViewModel.
 * The state can be set directly using [applyState].
 *
 * Example usage:
 *
 * ```
 * class FakeViewModel(
 *    initialState: State = State(),
 * ) : BaseFakeViewModel<State, Event, Effect>(initialState), ViewModel
 * ```
 */
abstract class BaseFakeViewModel<STATE, EVENT, EFFECT>(
    initialState: STATE,
) : BaseViewModel<STATE, EVENT, EFFECT>(initialState = initialState) {

    val events = mutableListOf<EVENT>()

    override fun event(event: EVENT) {
        events.add(event)
    }

    fun effect(effect: EFFECT) {
        emitEffect(effect)
    }

    fun applyState(state: STATE) {
        updateState { state }
    }
}
