package app.smallthings.email.feature.mcp.api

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
