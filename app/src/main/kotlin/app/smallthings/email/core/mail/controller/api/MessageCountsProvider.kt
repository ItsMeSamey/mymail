package app.smallthings.email.compat.legacy.message.controller

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.feature.search.legacy.SearchAccount
import app.smallthings.email.legacy.mail.filter.Base64
import java.util.StringTokenizer
import kotlinx.coroutines.flow.Flow

interface MessageCountsProvider {
    fun getMessageCounts(accountId: AccountId): MessageCounts
    fun getMessageCounts(searchAccount: SearchAccount): MessageCounts
    fun getMessageCounts(search: LocalMessageSearch): MessageCounts
    fun getMessageCountsFlow(search: LocalMessageSearch): Flow<MessageCounts>
    fun getUnreadMessageCount(accountId: AccountId, folderId: Long): Int
}

data class MessageCounts(val unread: Int, val starred: Int)

data class MessageReference(
    val accountId: AccountId,
    val folderId: Long,
    val uid: String,
) {
    fun toIdentityString(): String {
        return buildString {
            append(IDENTITY_VERSION_2)
            append(IDENTITY_SEPARATOR)
            append(Base64.encode(accountId.toString()))
            append(IDENTITY_SEPARATOR)
            append(Base64.encode(folderId.toString()))
            append(IDENTITY_SEPARATOR)
            append(Base64.encode(uid))
        }
    }

    fun equals(accountId: AccountId, folderId: Long, uid: String): Boolean {
        return this.accountId == accountId && this.folderId == folderId && this.uid == uid
    }

    fun withModifiedUid(newUid: String): MessageReference {
        return copy(uid = newUid)
    }

    companion object {
        private const val IDENTITY_VERSION_2 = '#'
        private const val IDENTITY_SEPARATOR = ":"

        @Suppress("ReturnCount", "MagicNumber")
        @JvmStatic
        fun parse(identity: String?): MessageReference? {
            if (identity == null || !identity.startsWith("$IDENTITY_VERSION_2$IDENTITY_SEPARATOR")) {
                return null
            }

            val tokens = StringTokenizer(identity.substring(2), IDENTITY_SEPARATOR, false)
            if (tokens.countTokens() < 3) {
                return null
            }

            val accountId = runCatching { AccountIdFactory.of(Base64.decode(tokens.nextToken())) }
                .getOrNull() ?: return null
            val folderId = Base64.decode(tokens.nextToken()).toLongOrNull() ?: return null
            val uid = Base64.decode(tokens.nextToken())
            return MessageReference(accountId, folderId, uid)
        }
    }
}

interface MessagingControllerMailChecker {
    fun checkMail(
        accountId: AccountId?,
        ignoreLastCheckedTime: Boolean,
        useManualWakeLock: Boolean,
        notify: Boolean,
        listener: MessagingListener?,
    )
}

/**
 * Interface for managing [MessagingListener] instances.
 *
 * Implementations of this registry allow components to register or unregister
 * listeners that receive messaging events, enabling decoupled event handling
 * within the messaging subsystem.
 */
interface MessagingControllerRegistry {

    fun addListener(listener: MessagingListener)

    fun removeListener(listener: MessagingListener)
}
