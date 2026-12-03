package app.smallthings.email.feature.mcp.tools

import app.smallthings.email.core.preference.network.StorageLimitKey

import app.smallthings.email.feature.mcp.api.McpReaderFormat
import app.smallthings.email.feature.mcp.backend.MailKey
import app.smallthings.email.feature.mcp.backend.MailMutation
import app.smallthings.email.feature.mcp.backend.MailQuery
import app.smallthings.email.feature.mcp.policy.Capability

/** These objects contain credentials or mail content. Never log their properties. */
sealed class McpCommand {
    final override fun toString(): String = "McpCommand(<redacted>)"

    class RequestConnection(val label: String) : McpCommand()
    class ClaimConnection(val requestId: String, val proof: String) : McpCommand()
    class OperationStatus(val connectionToken: String, val operationId: String) : McpCommand()
}

sealed class MailCommand(
    val connectionToken: String?,
    val operationId: String?,
    val capability: Capability,
    accountIds: Set<String>,
    /** Validated normalized arguments, without transport secrets or the operation ID. */
    val canonicalCommand: String,
) : McpCommand() {
    val accountIds: Set<String> = java.util.Collections.unmodifiableSet(LinkedHashSet(accountIds))

    sealed interface AppAction {
        class Keys(val offset: Int, val limit: Int) : AppAction
        class Describe(val key: String) : AppAction
        class Get(val key: String) : AppAction
        class Set(val key: String, val value: String) : AppAction
        sealed class Held(val folderId: Long) : AppAction {
            class ListPage(folderId: Long, val afterId: Long, val limit: Int) : Held(folderId)
            class Discard(folderId: Long, val id: Long, val revision: String) : Held(folderId)
        }
        class Open(val screen: String, val folderId: Long?, val messageId: Long?) : AppAction
        class SetReaderFormat(val key: MailKey, val format: McpReaderFormat) : AppAction
    }

    class Application(
        token: String?, operation: String?, capability: Capability,
        val accountId: String?, val action: AppAction, canonical: String,
    ) : MailCommand(token, operation, capability, setOfNotNull(accountId), canonical)

    class StorageUsage(token: String?, operationId: String?, canonical: String, val appView: Boolean = false) :
        MailCommand(token, operationId, Capability.READ, emptySet(), canonical)

    class ListAccounts(
        token: String?, operationId: String?, val offset: Int, val limit: Int, canonical: String,
    ) :
        MailCommand(token, operationId, Capability.READ, emptySet(), canonical)

    class FolderSettings(
        token: String?, operationId: String?, val accountId: String, val folderId: Long, canonical: String,
    ) : MailCommand(token, operationId, Capability.READ, setOf(accountId), canonical)

    class ListFolders(
        token: String?, operationId: String?, val accountId: String,
        val offset: Int, val limit: Int, canonical: String,
    ) : MailCommand(token, operationId, Capability.READ, setOf(accountId), canonical)

    class Search(
        token: String?, operationId: String?, val accountId: String, val query: MailQuery, canonical: String,
    ) : MailCommand(token, operationId, Capability.READ, setOf(accountId), canonical)

    class Read(
        token: String?, operationId: String?, val key: MailKey,
        val offset: Int, val limit: Int, val draft: Boolean,
        val attachmentOffset: Int, val attachmentLimit: Int, canonical: String,
    ) : MailCommand(token, operationId, Capability.READ, setOf(key.accountId), canonical)

    class ReadAttachment(
        token: String?, operationId: String?, val key: MailKey, val version: String,
        val index: Int, val offset: Int, val limit: Int, canonical: String,
    ) : MailCommand(token, operationId, Capability.READ, setOf(key.accountId), canonical)

    class Mutate(
        token: String?, operationId: String?, capability: Capability,
        val mutation: MailMutation, canonical: String,
    ) : MailCommand(token, operationId, capability, setOf(mutation.accountId), canonical)
}

/** Only fixed, non-content-bearing codes are exposed to the peer. */
class McpToolInputException(val code: String = "invalid_arguments") : IllegalArgumentException(code)


/** These global preferences may release recoverable content across all accounts. */
internal fun MailCommand.Application.changesGlobalMailCacheTarget(): Boolean {
    val setting = action as? MailCommand.AppAction.Set ?: return false
    if (accountId != null) return false
    val key = StorageLimitKey.fromKey(setting.key)
    return key?.isMailCacheTarget == true || key == StorageLimitKey.RENDERED_MESSAGES || key == StorageLimitKey.EXPIRED_PREVIEWS
}
