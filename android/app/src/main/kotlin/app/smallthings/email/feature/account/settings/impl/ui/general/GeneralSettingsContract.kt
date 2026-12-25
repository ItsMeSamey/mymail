package app.smallthings.email.feature.account.settings.impl.ui.general

import com.eygraber.uri.Uri
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.core.ui.setting.Settings
import app.smallthings.email.core.validation.input.IntegerInputField
import app.smallthings.email.core.validation.input.StringInputField
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.settings.api.AvatarEditorTarget
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.ValidateAccountNameError
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.ValidateMonogramError

internal interface GeneralSettingsContract {

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>

    data class State(
        val subtitle: String? = null,
        val name: StringInputField = StringInputField(),
        val color: IntegerInputField = IntegerInputField(),
        val avatarType: AvatarType = AvatarType.MONOGRAM,
        val avatar: Avatar? = null,
        val avatarMonogram: StringInputField = StringInputField(),
    )

    enum class AvatarType {
        MONOGRAM,
        IMAGE,
        ICON,
    }

    sealed interface Event {
        data class OnNameChange(val name: String) : Event
        data class OnColorChange(val color: Int) : Event
        data class OnAvatarChange(val avatar: Avatar) : Event
        data object OnSelectAvatarImageClick : Event
        data class OnAvatarImagePicked(val uri: Uri) : Event

        data object OnBackPressed : Event
    }

    sealed interface Effect {
        object NavigateBack : Effect
        object OpenAvatarImagePicker : Effect
    }

    interface Validator {
        fun validateName(name: String): Outcome<Unit, ValidateAccountNameError>
        fun validateMonogram(monogram: String): Outcome<Unit, ValidateMonogramError>
    }

    fun interface SettingsBuilder {
        fun build(
            accountId: AccountId,
            state: State,
            onEvent: (Event) -> Unit,
            onOpenAvatarEditor: (AvatarEditorTarget) -> Unit,
        ): Settings
    }
}
