package app.smallthings.email.core.android.account

/** Reconciles periodic mail work with an account's committed polling settings. */
fun interface AccountMailSyncScheduler {
    suspend fun reconcile(account: LegacyAccount)
}
