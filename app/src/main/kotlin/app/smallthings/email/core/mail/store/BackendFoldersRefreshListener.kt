package app.smallthings.email.legacy.mailstore

fun interface BackendFoldersRefreshListener {
    /** A completion belongs to one updater, not to this shared listener. */
    fun onBeforeFolderListRefresh(): suspend () -> Unit
}
