package app.smallthings.email.compat.legacy.message.controller

import app.smallthings.email.legacy.mail.filter.Base64
import java.util.StringTokenizer
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory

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
