package app.smallthings.email.feature.mcp.runtime

import app.smallthings.email.feature.mcp.api.McpAppNavigation
import app.smallthings.email.feature.mcp.api.McpAppNavigationException
import app.smallthings.email.feature.mcp.api.McpPreparedNavigation
import app.smallthings.email.feature.mcp.api.McpAppSettings
import app.smallthings.email.feature.mcp.api.McpSettingException
import app.smallthings.email.feature.mcp.backend.MailBackendException
import app.smallthings.email.feature.mcp.tools.MailCommand
import java.security.MessageDigest

/** The owner resolves each typed target. No caller-controlled intents or preference-store access. */
internal class McpApplicationTools(
    private val settings: McpAppSettings,
    private val navigation: McpAppNavigation,
    val heldFolders: McpHeldFolderTools? = null,
) {
    private val budget = MailResultBudget()

    suspend fun prepareNavigation(command: MailCommand.Application): McpPreparedNavigation? {
        return try {
            when (val action = command.action) {
                is MailCommand.AppAction.Open ->
                    navigation.prepare(action.screen, command.accountId, action.folderId, action.messageId)
                is MailCommand.AppAction.SetReaderFormat ->
                    navigation.prepareReaderFormat(action.key.accountId, action.key.folderId, action.key.messageId, action.format)
                else -> null
            }
        } catch (failure: McpAppNavigationException) {
            throw MailBackendException(failure.code)
        }
    }

    fun fingerprint(command: MailCommand.Application, prepared: McpPreparedNavigation?): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(command.canonicalCommand.toByteArray(Charsets.UTF_8))
        if (prepared != null) {
            digest.update(0.toByte())
            digest.update(prepared.revision.toByteArray(Charsets.UTF_8))
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private inline fun <T> setting(action: () -> T): T = try {
        action()
    } catch (failure: McpSettingException) {
        throw MailBackendException(failure.reason.wireName)
    } catch (_: IllegalArgumentException) {
        throw MailBackendException("invalid_setting")
    }

    suspend fun read(command: MailCommand.Application): Map<String, Any?> {
        val result: Map<String, Any?> = when (val action = command.action) {
            is MailCommand.AppAction.Keys -> {
                val all = setting { settings.keys(command.accountId) }.distinct().sorted()
                val page = all.drop(action.offset).take(action.limit)
                val next = action.offset.toLong() + page.size
                mapOf("keys" to page, "next_offset" to next.takeIf { it < all.size })
            }
            is MailCommand.AppAction.Describe -> {
                val definition = setting { settings.describe(command.accountId, action.key) }
                buildMap {
                    put("key", action.key)
                    put("scope", if (command.accountId == null) "application" else "account")
                    put("type", definition.kind.wireName)
                    put("writable", definition.writable)
                    definition.description?.let { put("description", it) }
                    definition.choices?.let { put("choices", it) }
                    definition.range?.let {
                        put("minimum", it.first)
                        put("maximum", it.last)
                    }
                    definition.maxLength?.let { put("max_length", it) }
                }
            }
            is MailCommand.AppAction.Get -> mapOf("key" to action.key, "value" to setting { settings.read(command.accountId, action.key) })
            else -> throw MailBackendException("invalid_read")
        }
        return budget.requireFits(result)
    }

    fun write(command: MailCommand.Application, commit: (() -> String) -> String): Map<String, Any?> {
        val action = command.action as? MailCommand.AppAction.Set ?: throw MailBackendException("invalid_operation")
        val value = setting { settings.write(command.accountId, action.key, action.value, commit) }
        return budget.requireFits(mapOf("key" to action.key, "value" to value, "delivery" to "accepted"))
    }
}
