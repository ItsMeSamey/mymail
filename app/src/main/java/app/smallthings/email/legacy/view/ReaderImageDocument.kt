package app.smallthings.email.legacy.view

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import java.security.MessageDigest
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object ReaderImageDocument {
    fun cacheKey(info: MessageViewInfo): String? {
        val message = info.message as? LocalMessage ?: return null
        val source = info.text ?: return null
        if (!info.hasExternalImages || info.cryptoResultAnnotation != null ||
            message.databaseId <= 0 || message.messagePartId <= 0
        ) return null
        return messageKey(message.makeMessageReference(), message.databaseId, message.messagePartId, source)
    }

    fun url(value: String): String? {
        val uri = value.toHttpUrlOrNull() ?: return null
        if (!uri.isHttps || uri.username.isNotEmpty() || uri.password.isNotEmpty()) return null
        return uri.newBuilder().fragment(null).build().toString()
    }

    fun messageKey(reference: MessageReference, databaseId: Long, messagePartId: Long, source: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(source.toByteArray())
        return reference.toIdentityString() + ":" + databaseId + ":" + messagePartId + ":" +
            digest.toHexString()
    }
}
