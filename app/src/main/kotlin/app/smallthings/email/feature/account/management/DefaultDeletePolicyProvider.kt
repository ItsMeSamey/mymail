package app.smallthings.email.legacy.account

import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.android.account.FixedAccountSettings
import app.smallthings.email.core.common.mail.Protocols

class DefaultDeletePolicyProvider : DeletePolicyProvider {
    override fun getDeletePolicy(accountType: String): DeletePolicy {
        return when (accountType) {
            Protocols.IMAP, Protocols.POP3, "demo" -> FixedAccountSettings.DELETE_POLICY
            else -> throw AssertionError("Unhandled case: $accountType")
        }
    }
}
