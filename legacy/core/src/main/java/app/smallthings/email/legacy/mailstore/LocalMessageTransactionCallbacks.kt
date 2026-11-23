package app.smallthings.email.legacy.mailstore

import app.smallthings.email.feature.account.AccountId

/**
 * Notifications emitted by a controller-owned local transaction run only after its outer commit.
 * Scope ownership is thread-confined; callbacks are never retained after the owner exits.
 */
object LocalMessageTransactionCallbacks {
    internal class Scope(
        val accountId: AccountId,
        val callbacks: MutableList<Runnable> = mutableListOf(),
    )

    private val current = ThreadLocal<Scope>()

    internal fun begin(accountId: AccountId): Scope {
        check(current.get() == null) { "A local notification scope is already active" }
        return Scope(accountId).also(current::set)
    }

    internal fun end(scope: Scope) {
        check(current.get() === scope) { "Local notification scope ownership changed" }
        current.remove()
    }

    /** Called by Java LocalStore as well as controller notification and listener boundaries. */
    @JvmStatic
    fun runOrDefer(accountId: AccountId, callback: Runnable) {
        val scope = current.get()
        if (scope == null) {
            callback.run()
        } else {
            check(scope.accountId == accountId) { "Cross-account notification is not supported" }
            scope.callbacks += callback
        }
    }
}
