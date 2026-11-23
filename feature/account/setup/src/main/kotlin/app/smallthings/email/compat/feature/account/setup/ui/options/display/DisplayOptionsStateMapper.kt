package app.smallthings.email.compat.feature.account.setup.ui.options.display

import app.smallthings.email.compat.feature.account.common.domain.entity.AccountDisplayOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.State
import app.smallthings.email.core.validation.input.StringInputField

internal fun AccountState.toDisplayOptionsState(): State {
    val options = displayOptions
    return if (options == null) {
        State(
            accountName = StringInputField(emailAddress ?: ""),
            // displayName = StringInputField(""),
            // TODO: get display name from: preferences.defaultAccount?.senderName ?: ""
        )
    } else {
        State(
            accountName = StringInputField(options.accountName),
            displayName = StringInputField(options.displayName),
            emailSignature = StringInputField(options.emailSignature ?: ""),
        )
    }
}

internal fun State.toAccountDisplayOptions(): AccountDisplayOptions {
    return AccountDisplayOptions(
        accountName = accountName.value,
        displayName = displayName.value,
        emailSignature = emailSignature.value.takeIf { it.isNotEmpty() },
    )
}
