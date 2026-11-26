package app.smallthings.email.feature.mcp.api

/** User-facing settings. A null account ID selects application settings. */
interface McpAppSettings {
    fun keys(accountId: String?): List<String>
    fun read(accountId: String?, key: String): String
    /** Returns the effective value upon admission. Application preference owners flush to storage asynchronously. */
    fun write(accountId: String?, key: String, value: String, commit: (() -> String) -> String): String
}
