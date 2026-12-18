package app.smallthings.email.legacy.controller

import app.smallthings.email.legacy.storage.RobolectricTest
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals

class HeldMailActionsDigestTest : RobolectricTest() {
    @Test
    fun `empty signatures exactly preserve historical slot order framing and UTF-8 replacement`() {
        val operation = "empty_trash"
        val payload = "{\"mailbox\":\"雪\"}"
        for (reviewer in listOf(null, "", "☃", "inside\u0000text")) {
            for (server in listOf(null, "", "é/☃", "\uD800/\uDC00")) {
                for (orphaned in listOf(false, true)) {
                    val digest = MessageDigest.getInstance("SHA-256")
                    val expected = listOf(
                        reviewer ?: "local-ui", "account", "42", Long.MAX_VALUE.toString(), "generation",
                        operation, orphaned.toString(), server?.let { "+$it" } ?: "-", "null", "scope", payload,
                    )
                    for (value in expected) {
                        val bytes = value.toByteArray(Charsets.UTF_8)
                        digest.update(bytes.size.toString().toByteArray(Charsets.US_ASCII))
                        digest.update(':'.code.toByte())
                        digest.update(bytes)
                    }
                    assertEquals(base64(digest.digest()), HeldReviewDigest.empty(
                        operation, payload, Long.MAX_VALUE, 42, "generation", reviewer,
                        "account", server, null, "scope", orphaned,
                    ))
                }
            }
        }
    }

    @Test
    fun `ordinary queue signatures hash command newline and canonical payload unchanged`() {
        val operation = "move_or_copy"
        val canonical = "{\"mailbox\":\"雪\"}"
        val expected = MessageDigest.getInstance("SHA-256")
            .digest("$operation\n$canonical".toByteArray(Charsets.UTF_8))
        assertEquals(base64(expected), HeldReviewDigest.ordinary(operation, canonical))
    }

    private fun base64(bytes: ByteArray): String =
        android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
}
