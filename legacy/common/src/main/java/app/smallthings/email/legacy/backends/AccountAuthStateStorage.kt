package app.smallthings.email.legacy.backends

import app.smallthings.email.legacy.mail.oauth.AuthStateStorage
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId

class AccountAuthStateStorage(
    private val accountManager: LegacyAccountManager,
    private var accountId: AccountId,
) : AuthStateStorage {
    override fun getAuthorizationState(): String? {
        return getAccountById(accountId).oAuthState
    }

    override fun updateAuthorizationState(authorizationState: String?) {
        accountManager.updateSync(accountId) { account -> account.copy(oAuthState = authorizationState) }
            ?: error("Account not found: $accountId")
    }

    override fun updateAuthorizationStateIfUnchanged(expected: String?, authorizationState: String?): Boolean {
        if (expected == authorizationState) {
            // Compare-only requests linearize at this synchronized account snapshot read, without a disk write.
            val current = accountManager.findById(accountId) ?: return false
            return current.oAuthState == expected
        }
        var updated = false
        accountManager.updateSync(accountId) { account ->
            updated = account.oAuthState == expected
            if (updated) {
                if (account.oAuthState == authorizationState) account else account.copy(oAuthState = authorizationState)
            } else {
                account
            }
        } ?: return false
        return updated
    }

    private fun getAccountById(accountId: AccountId): LegacyAccount {
        return accountManager.findById(accountId)
            ?: error("Account not found: $accountId")
    }
}
