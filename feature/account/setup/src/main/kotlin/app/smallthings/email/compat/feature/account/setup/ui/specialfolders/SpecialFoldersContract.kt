package app.smallthings.email.compat.feature.account.setup.ui.specialfolders

import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOption
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel

interface SpecialFoldersContract {

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>

    interface FormUiModel {
        fun event(event: FormEvent, formState: FormState): FormState
    }

    data class State(
        val formState: FormState = FormState(),

        val isManualSetup: Boolean = false,
        val isSuccess: Boolean = false,
        val error: Failure? = null,
        val isLoading: Boolean = true,
    )

    data class FormState(
        val archiveSpecialFolderOptions: List<SpecialFolderOption> = emptyList(),
        val draftsSpecialFolderOptions: List<SpecialFolderOption> = emptyList(),
        val sentSpecialFolderOptions: List<SpecialFolderOption> = emptyList(),
        val spamSpecialFolderOptions: List<SpecialFolderOption> = emptyList(),
        val trashSpecialFolderOptions: List<SpecialFolderOption> = emptyList(),

        val selectedArchiveSpecialFolderOption: SpecialFolderOption = SpecialFolderOption.None(true),
        val selectedDraftsSpecialFolderOption: SpecialFolderOption = SpecialFolderOption.None(true),
        val selectedSentSpecialFolderOption: SpecialFolderOption = SpecialFolderOption.None(true),
        val selectedSpamSpecialFolderOption: SpecialFolderOption = SpecialFolderOption.None(true),
        val selectedTrashSpecialFolderOption: SpecialFolderOption = SpecialFolderOption.None(true),
    )

    sealed interface Event {
        data object LoadSpecialFolderOptions : Event
        data object OnRetryClicked : Event
        data object OnNextClicked : Event
        data object OnBackClicked : Event
    }

    sealed interface FormEvent : Event {
        data class ArchiveFolderChanged(val specialFolderOption: SpecialFolderOption) : FormEvent
        data class DraftsFolderChanged(val specialFolderOption: SpecialFolderOption) : FormEvent
        data class SentFolderChanged(val specialFolderOption: SpecialFolderOption) : FormEvent
        data class SpamFolderChanged(val specialFolderOption: SpecialFolderOption) : FormEvent
        data class TrashFolderChanged(val specialFolderOption: SpecialFolderOption) : FormEvent
    }

    sealed interface Effect {
        data class NavigateNext(
            val isManualSetup: Boolean,
        ) : Effect

        data object NavigateBack : Effect
    }

    sealed interface Failure {
        data class LoadFoldersFailed(val messageFromServer: String?) : Failure
    }
}
