package app.smallthings.email.feature.account.settings.impl.ui.general

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.Effect
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.Event
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.State
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.ViewModel

internal class FakeGeneralSettingsViewModel(initialState: State = State()) : ViewModel {
    override val state = MutableStateFlow(initialState)
    override val effect = MutableSharedFlow<Effect>(extraBufferCapacity = 1)
    val events = mutableListOf<Event>()
    override fun event(event: Event) { events += event }
    fun effect(value: Effect) { check(effect.tryEmit(value)) }
}
