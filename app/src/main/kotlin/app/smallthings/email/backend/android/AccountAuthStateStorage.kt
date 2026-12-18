package app.smallthings.email.legacy.backends

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage
import java.io.IOException

class AccountAuthStateStorage(
    private val accountManager: LegacyAccountManager,
    account: LegacyAccount,
) : AuthStateStorage {
    private val accountId = account.id
    private val incoming = account.incomingServerSettings.snapshot()
    private val outgoing = account.outgoingServerSettings.snapshot()
    private val wasFinished = account.isFinishedSetup

    override fun getAuthorizationState(): String? {
        val account = accountManager.findById(accountId) ?: throw staleBinding()
        if (!hasSameBinding(account)) throw staleBinding()
        return account.oAuthState
    }

    override fun updateAuthorizationState(authorizationState: String?) {
        if (!updateIfCurrent(authorizationState) { true }) throw staleBinding()
    }

    override fun updateAuthorizationStateIfUnchanged(expected: String?, authorizationState: String?): Boolean {
        if (expected == authorizationState) {
            // A synchronized account snapshot is sufficient when no persistence is needed.
            val current = accountManager.findById(accountId) ?: return false
            return hasSameBinding(current) && current.oAuthState == expected
        }
        return updateIfCurrent(authorizationState) { it == expected }
    }

    private fun updateIfCurrent(authorizationState: String?, matchesState: (String?) -> Boolean): Boolean {
        return try {
            accountManager.updateSync(accountId) { account ->
                // Abort the synchronized transform before the manager can persist a stale update.
                if (!hasSameBinding(account) || !matchesState(account.oAuthState)) throw BindingChanged()
                account.copy(oAuthState = authorizationState)
            } != null
        } catch (_: BindingChanged) {
            false
        }
    }

    private class BindingChanged : RuntimeException()

    private fun hasSameBinding(account: LegacyAccount): Boolean =
        account.isFinishedSetup == wasFinished &&
            account.incomingServerSettings == incoming &&
            account.outgoingServerSettings == outgoing

    private fun staleBinding() = IOException("Account settings changed; retry the connection")

    private fun ServerSettings.snapshot(): ServerSettings = copy(extra = extra.toMap())
}
