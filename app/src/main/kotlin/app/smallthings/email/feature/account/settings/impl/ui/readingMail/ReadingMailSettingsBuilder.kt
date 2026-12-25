package app.smallthings.email.feature.account.settings.impl.ui.readingMail

import app.smallthings.email.android.R
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.SettingValue.Select.SelectOption
import app.smallthings.email.core.ui.setting.Settings
import app.smallthings.email.feature.account.settings.impl.ui.AccountPageOptions
import kotlinx.collections.immutable.persistentListOf

class ReadingMailSettingsBuilder(
    private val resources: StringsResourceManager,
) : ReadingMailSettingsContract.SettingsBuilder {
    private val options = AccountPageOptions.reading.choices(resources)

    override fun build(
        state: ReadingMailSettingsContract.State,
        onEvent: (ReadingMailSettingsContract.Event) -> Unit,
    ): Settings = persistentListOf(
        SettingValue.Select(
            id = ReadingMailSettingId.SHOW_PICTURES,
            title = { resources.stringResource(R.string.account_settings_show_pictures_label) },
            description = { null },
            icon = { null },
            value = state.showPictures,
            options = options,
        ),
    )
}

interface ReadingMailSettingsContract {
    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>

    data class State(
        val subtitle: String? = null,
        val showPictures: SelectOption,
    )

    sealed interface Event {
        data object OnBackPressed : Event
        data class OnShowPicturesChange(val showPictures: SelectOption) : Event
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
