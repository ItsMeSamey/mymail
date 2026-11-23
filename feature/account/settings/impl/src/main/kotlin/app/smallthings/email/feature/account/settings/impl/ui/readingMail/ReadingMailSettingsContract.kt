package app.smallthings.email.feature.account.settings.impl.ui.readingMail

import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.core.ui.setting.SettingValue.Select.SelectOption
import app.smallthings.email.core.ui.setting.Settings

interface ReadingMailSettingsContract {
    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>

    data class State(
        val subtitle: String? = null,
        val showPictures: SelectOption,
        val isMarkMessageAsReadOnView: Boolean = false,
    )

    sealed interface Event {
        data object OnBackPressed : Event
        data class OnShowPicturesChange(val showPictures: SelectOption) : Event
        data class OnIsMarkMessageAsReadOnViewToggle(val isMarkMessageAsReadOnView: Boolean) : Event
    }

    sealed interface Effect {
        object NavigateBack : Effect
    }

    fun interface SettingsBuilder {
        fun build(
            state: State,
            onEvent: (Event) -> Unit,
        ): Settings
    }
}
