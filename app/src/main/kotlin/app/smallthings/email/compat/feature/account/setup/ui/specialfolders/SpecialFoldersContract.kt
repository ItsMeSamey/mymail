package app.smallthings.email.compat.feature.account.setup.ui.specialfolders

import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOption
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderOptions
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel

private val noFolderOptions = SpecialFolderOptions(false, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
private val noSuggestion = SpecialFolderOption.None(isAutomatic = true)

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
        val options: SpecialFolderOptions = noFolderOptions,
        val selections: List<SpecialFolderOption> = Role.entries.map { it.offered(options).firstOrNull() ?: noSuggestion },
    ) {
        internal operator fun get(role: Role) = selections[role.ordinal]
        internal fun select(event: FormEvent, flags: Int = 1): FormState {
            val offered = event.choice in event.role.offered(options)
            if (SpecialFoldersPolicy.plan(SpecialFoldersPolicy.Input.Select, flags, offered) == 0) return this
            return copy(selections = selections.toMutableList().apply { set(event.role.ordinal, event.choice) })
        }
    }

    enum class Role { Archive, Drafts, Sent, Spam, Trash;
        internal fun offered(options: SpecialFolderOptions) = when (this) {
            Archive -> options.archiveSpecialFolderOptions
            Drafts -> options.draftsSpecialFolderOptions
            Sent -> options.sentSpecialFolderOptions
            Spam -> options.spamSpecialFolderOptions
            Trash -> options.trashSpecialFolderOptions
        }
    }

    sealed interface Event {
        data object LoadSpecialFolderOptions : Event
        data object OnRetryClicked : Event
        data object OnNextClicked : Event
        data object OnBackClicked : Event
    }

    data class FormEvent(val role: Role, val choice: SpecialFolderOption) : Event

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
