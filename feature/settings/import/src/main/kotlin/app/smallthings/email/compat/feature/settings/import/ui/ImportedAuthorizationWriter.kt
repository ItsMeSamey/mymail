package app.smallthings.email.compat.feature.settings.import.ui

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager

/** Only the account/registration snapshot that started this browser request may receive its tokens. */
internal suspend fun LegacyAccountManager.saveImportedAuthorization(
    expected: LegacyAccount,
    authorizationState: String,
): Boolean {
    var committed = false
    val result = update(expected.id) { current ->
        committed = current.oAuthState == expected.oAuthState &&
            current.email == expected.email &&
            current.incomingServerSettings == expected.incomingServerSettings &&
            current.outgoingServerSettings == expected.outgoingServerSettings
        if (committed) current.copy(oAuthState = authorizationState) else current
    }
    return result != null && committed
}
