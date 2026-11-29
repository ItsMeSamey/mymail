package app.smallthings.email.feature.mcp.api

interface McpAppNavigation {
    suspend fun prepare(
        screen: String,
        accountId: String?,
        folderId: Long?,
        messageId: Long?,
    ): McpPreparedNavigation

    /** Resolves one already selected reader session. This never opens a reader. */
    suspend fun prepareReaderFormat(
        accountId: String,
        folderId: Long,
        messageId: Long,
        format: McpReaderFormat,
    ): McpPreparedNavigation
}

enum class McpReaderFormat(val wireName: String) {
    PLAIN("plain"),
    HTML("html"),
}

interface McpPreparedNavigation {
    /** An opaque fingerprint of the resolved local destination. */
    val revision: String

    /**
     * Revalidates the destination and dispatches the app-owned foreground action. [commit] must revalidate
     * authorization and run the supplied block synchronously on the dispatch thread. It must use
     * only nonblocking, in-memory checks.
     *
     * Returns `launch_requested` after an Android start request, or `format_requested`
     * or `unchanged` for a reader session's format selection.
     */
    suspend fun launch(commit: (() -> String) -> String): String
}

/** The foreground action was rejected before dispatch. */
class McpAppNavigationException(val code: String) : IllegalStateException(code)
