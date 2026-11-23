package app.smallthings.email.core.ui.contract.mvi

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.StateFlow

/**
 * Interface for a unidirectional view model with side-effects ([EFFECT]). It has a [STATE] and can handle [EVENT]'s.
 *
 * @param STATE The type that represents the state of the ViewModel. For example, the UI state of a screen can be
 * represented as a state.
 * @param EVENT The type that represents user actions that can occur and should be handled by the ViewModel. For
 * example, a button click can be represented as an event.
 * @param EFFECT The  type that represents side-effects that can occur in response to the state changes. For example,
 * a navigation event can be represented as an effect.
 */
public interface UnidirectionalViewModel<STATE, EVENT, EFFECT> {
    /**
     * The current [STATE] of the view model.
     */
    public val state: StateFlow<STATE>

    /**
     * The side-effects ([EFFECT]) produced by the view model.
     */
    public val effect: SharedFlow<EFFECT>

    /**
     * Delivers UI effects to one active screen.
     *
     * Call inside the screen's STARTED lifecycle scope. The handler must finish synchronously;
     * navigation may cancel that scope, so acknowledgement must not require a suspension.
     * Implementations without durable delivery retain their existing broadcast behavior.
     */
    public suspend fun collectEffects(onEffect: (EFFECT) -> Unit) {
        effect.collect { onEffect(it) }
    }

    /**
     * Handles an [EVENT] and updates the [STATE] of the view model.
     *
     * @param event The [EVENT] to handle.
     */
    public fun event(event: EVENT)
}
