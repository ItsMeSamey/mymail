package app.smallthings.email.legacy.account

import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.common.mail.Protocols

/**
 * Decides which [DeletePolicy] an account uses by default.
 */
interface DeletePolicyProvider {
    /**
     * Returns the [DeletePolicy] an account of type [accountType] should use by default.
     *
     * @param accountType The protocol identifier of the incoming server of an account. See [Protocols].
     */
    fun getDeletePolicy(accountType: String): DeletePolicy
}
