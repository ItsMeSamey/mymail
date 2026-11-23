package app.smallthings.email.compat.feature.account.setup.ui.specialfolders

import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.FormEvent
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.FormState
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract.FormUiModel

class FakeSpecialFoldersFormUiModel : FormUiModel {

    val events = mutableListOf<FormEvent>()

    override fun event(
        event: FormEvent,
        formState: FormState,
    ): FormState {
        events.add(event)
        return formState
    }
}
