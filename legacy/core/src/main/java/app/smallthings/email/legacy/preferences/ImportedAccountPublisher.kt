package app.smallthings.email.legacy.preferences

import app.smallthings.email.core.android.account.LegacyAccount

/** Publishes a provisioned account and its deferred folder preferences in one storage commit. */
fun interface ImportedAccountPublisher {
    suspend fun publishImportedAccount(account: LegacyAccount, pendingFolderSettings: Map<String, String?>)
}
