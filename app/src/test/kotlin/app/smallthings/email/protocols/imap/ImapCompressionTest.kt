package app.smallthings.email.legacy.mail.store.imap

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.OutputStream
import java.util.Random
import java.util.zip.Inflater
import org.junit.Test

class ImapCompressionTest {
    @Test
    fun `each flush delivers the complete command or binary literal without ending the stream`() {
        val wire = ByteArrayOutputStream()
        val peer = Inflater(true)
        val literal = ByteArray(131_073).also { Random(4).nextBytes(it) }
        val chunks = listOf(
            byteArrayOf(),
            "4 IDLE\r\n".encodeToByteArray(),
            "DONE\r\n".encodeToByteArray(),
            "5 APPEND INBOX {131073}\r\n".encodeToByteArray(),
            literal,
            "\r\n6 NOOP\r\n".encodeToByteArray(),
            byteArrayOf(),
        )

        try {
            lateinit var compressed: OutputStream
            setUpImapCompression(byteArrayOf().inputStream(), wire) { input, output ->
                input.close()
                compressed = output
            }
            compressed.use { output ->
                for (chunk in chunks) {
                    var offset = 0
                    while (offset < chunk.size) {
                        val count = minOf(1_019, chunk.size - offset)
                        output.write(chunk, offset, count)
                        offset += count
                    }
                    output.flush()
                    peer.setInput(wire.toByteArray())
                    wire.reset()
                    val plain = ByteArrayOutputStream()
                    val buffer = ByteArray(4_096)
                    while (!peer.needsInput()) {
                        val count = peer.inflate(buffer)
                        plain.write(buffer, 0, count)
                        check(count > 0 || peer.needsInput())
                    }
                    assertThat(plain.toByteArray().contentEquals(chunk)).isTrue()
                    assertThat(peer.finished()).isFalse()
                }
            }
            peer.setInput(wire.toByteArray())
            peer.inflate(ByteArray(1))
            assertThat(peer.finished()).isTrue()
        } finally {
            peer.end()
        }
    }

    @Test
    fun `incomplete compressed server response fails at EOF`() {
        assertFailure {
            setUpImapCompression(byteArrayOf(0).inputStream(), ByteArrayOutputStream()) { input, output ->
                output.close()
                input.use { it.readBytes() }
            }
        }.isInstanceOf<EOFException>()
    }
}
