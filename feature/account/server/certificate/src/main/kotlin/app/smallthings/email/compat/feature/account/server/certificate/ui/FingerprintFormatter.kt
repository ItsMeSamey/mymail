package app.smallthings.email.compat.feature.account.server.certificate.ui

import okio.ByteString

/** Hexadecimal bytes with break opportunities only between bytes. Rendering owns typography and colors. */
internal fun interface FingerprintFormatter {
    fun format(fingerprint: ByteString): String
}

internal class DefaultFingerprintFormatter : FingerprintFormatter {
    override fun format(fingerprint: ByteString): String {
        require(fingerprint.size > 0)
        return fingerprint.hex().uppercase().chunked(2).joinToString(":\u200B")
    }
}
