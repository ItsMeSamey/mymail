package app.smallthings.email.legacy.ui.identity

import app.smallthings.email.core.android.account.Identity

class IdentityFormatter {
    fun getDisplayName(identity: Identity): String = identity.email.orEmpty().trim()
}
