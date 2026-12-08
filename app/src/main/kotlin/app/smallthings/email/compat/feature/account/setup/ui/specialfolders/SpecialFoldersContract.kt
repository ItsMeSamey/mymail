package app.smallthings.email.compat.feature.account.setup.ui.specialfolders

import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOption
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel

interface SpecialFoldersContract {

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>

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
    ) {
        internal fun select(event: FormEvent): FormState {
            val choice = event.specialFolderOption
            return when (event) {
                is FormEvent.ArchiveFolderChanged ->
                    if (choice in archiveSpecialFolderOptions) copy(selectedArchiveSpecialFolderOption = choice) else this
                is FormEvent.DraftsFolderChanged ->
                    if (choice in draftsSpecialFolderOptions) copy(selectedDraftsSpecialFolderOption = choice) else this
                is FormEvent.SentFolderChanged ->
                    if (choice in sentSpecialFolderOptions) copy(selectedSentSpecialFolderOption = choice) else this
                is FormEvent.SpamFolderChanged ->
                    if (choice in spamSpecialFolderOptions) copy(selectedSpamSpecialFolderOption = choice) else this
                is FormEvent.TrashFolderChanged ->
                    if (choice in trashSpecialFolderOptions) copy(selectedTrashSpecialFolderOption = choice) else this
            }
        }
    }

    sealed interface Event {
        data object LoadSpecialFolderOptions : Event
        data object OnRetryClicked : Event
        data object OnNextClicked : Event
        data object OnBackClicked : Event
    }

    sealed interface FormEvent : Event {
        val specialFolderOption: SpecialFolderOption

        data class ArchiveFolderChanged(override val specialFolderOption: SpecialFolderOption) : FormEvent
        data class DraftsFolderChanged(override val specialFolderOption: SpecialFolderOption) : FormEvent
        data class SentFolderChanged(override val specialFolderOption: SpecialFolderOption) : FormEvent
        data class SpamFolderChanged(override val specialFolderOption: SpecialFolderOption) : FormEvent
        data class TrashFolderChanged(override val specialFolderOption: SpecialFolderOption) : FormEvent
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
