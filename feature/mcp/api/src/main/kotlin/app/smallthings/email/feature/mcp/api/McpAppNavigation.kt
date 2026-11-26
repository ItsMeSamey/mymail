package app.smallthings.email.feature.mcp.api

interface McpAppNavigation {
    suspend fun prepare(
        screen: String,
        accountId: String?,
        folderId: Long?,
        messageId: Long?,
    ): McpPreparedNavigation
}

interface McpPreparedNavigation {
    /** An opaque fingerprint of the resolved local destination. */
    val revision: String

    /**
     * Revalidates the destination and requests the app-owned activity. [commit] must revalidate
     * authorization and run the supplied block synchronously on the dispatch thread. It must use
     * only nonblocking, in-memory checks.
     *
     * Returns `launch_requested` when the Android start call completes.
     */
    suspend fun launch(commit: (() -> String) -> String): String
}

/** The activity was not dispatched. */
class McpAppNavigationException(val code: String) : IllegalStateException(code)
