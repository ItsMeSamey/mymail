package app.smallthings.email.feature.mcp.api

import android.content.Context

fun interface McpAccountRemoval {
    fun remove(accountId: String, removeAccount: () -> Unit)
}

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

/** User-facing settings. A null account ID selects application settings. */
interface McpAppSettings {
    fun keys(accountId: String?): List<String>
    fun describe(accountId: String?, key: String): McpSettingDefinition
    fun read(accountId: String?, key: String): String
    /** Returns the effective value upon admission. Application preference owners flush to storage asynchronously. */
    fun write(accountId: String?, key: String, value: String, commit: (() -> String) -> String): String
}

data class McpSettingDefinition(
    val kind: Kind,
    val writable: Boolean,
    val choices: List<String>? = null,
    val range: IntRange? = null,
    val maxLength: Int? = null,
    val description: String? = null,
) {
    enum class Kind(val wireName: String) {
        BOOLEAN("boolean"),
        CHOICE("choice"),
        INTEGER("integer"),
        TEXT("text"),
        MULTI_CHOICE("multi_choice"),
    }
}

/** Reasons safe to disclose to the authenticated caller. The rejected value is never included. */
class McpSettingException(val reason: Reason) : IllegalArgumentException(reason.wireName) {
    enum class Reason(val wireName: String) {
        UNKNOWN_ACCOUNT("unknown_account"),
        UNSUPPORTED_SETTING("unsupported_setting"),
        INVALID_VALUE("invalid_setting_value"),
        FIXED_SETTING("fixed_setting"),
    }
}

interface McpSettingsNavigation {
    fun open(context: Context)
}
