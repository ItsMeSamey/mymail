package app.smallthings.email.feature.mcp.policy

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Fixed-size expiring credentials. The private signing key stays in the policy journal. */
internal object McpSessionTokens {
    const val LIFETIME_MS = 24 * 60 * 60_000L
    private const val EXPIRY_HEX_LENGTH = 12
    private const val PAYLOAD_HEX_LENGTH = 32
    private const val MAX_EXPIRY = 0xffffffffffffL
    private const val TAG_BYTES = 16
    private const val DOMAIN = "email-mcp-session-v1:"

    fun issue(connectionId: String, key: String, expiresAt: Long, nonce: String): String {
        require(expiresAt in 1..MAX_EXPIRY && nonce.length == PAYLOAD_HEX_LENGTH - EXPIRY_HEX_LENGTH)
        val payload = expiresAt.toString(16).padStart(EXPIRY_HEX_LENGTH, '0') + nonce
        return payload + authenticator(connectionId, key, payload)
    }

    fun expiresAt(connectionId: String, key: String, token: String, now: Long): Long? {
        val expiresAt = token.take(EXPIRY_HEX_LENGTH).toLongOrNull(16) ?: return null
        if (now < 0 || expiresAt <= now || expiresAt - now > LIFETIME_MS) return null
        val payload = token.take(PAYLOAD_HEX_LENGTH)
        val actual = token.drop(PAYLOAD_HEX_LENGTH).toByteArray(Charsets.US_ASCII)
        val expected = authenticator(connectionId, key, payload).toByteArray(Charsets.US_ASCII)
        return expiresAt.takeIf { MessageDigest.isEqual(expected, actual) }
    }

    private fun authenticator(connectionId: String, key: String, payload: String): String {
        val bytes = ByteArray(key.length / 2) { index ->
            key.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(bytes, "HmacSHA256"))
        val tag = mac.doFinal((DOMAIN + connectionId + ":" + payload).toByteArray(Charsets.US_ASCII))
        return tag.take(TAG_BYTES).joinToString("") { "%02x".format(it) }
    }
}
