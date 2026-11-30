package app.smallthings.email.legacy.view

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import java.security.MessageDigest
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal class ReaderImageDocument(
    val messageKey: String, imageUrls: Set<String>, cachedAliases: Map<String, String>, val generation: Long,
) {
    val imageUrls = imageUrls.toSet()
    val cachedAliases = cachedAliases.toMap()

    companion object {
        fun url(value: String): String? {
            val uri = value.toHttpUrlOrNull() ?: return null
            if (!uri.isHttps || uri.username.isNotEmpty() || uri.password.isNotEmpty()) return null
            return uri.newBuilder().fragment(null).build().toString()
        }

        fun messageKey(reference: MessageReference, databaseId: Long, messagePartId: Long, source: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(source.toByteArray())
            return reference.toIdentityString() + ":" + databaseId + ":" + messagePartId + ":" +
                digest.joinToString("") { "%02x".format(it) }
        }
    }
}
