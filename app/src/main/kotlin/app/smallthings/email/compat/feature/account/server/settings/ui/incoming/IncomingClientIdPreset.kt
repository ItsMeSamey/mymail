package app.smallthings.email.compat.feature.account.server.settings.ui.incoming

import app.smallthings.email.legacy.mail.store.imap.ClientIdPresets

/** Legacy inheritance is resolved during account bootstrap; new/missing choices are explicit Mobile. */
internal fun normalizeIncomingClientIdPresetKey(key: String?): String = when (key) {
    null, "", ClientIdPresets.DEFAULT_KEY -> ClientIdPresets.EMAIL_MOBILE.key
    else -> key
}
