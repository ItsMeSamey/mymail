package app.smallthings.email.legacy.mail.filter

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Test

class Base64OutputStreamTest {
    @Test fun flushDoesNotFinalizePartialInputAndCloseLeavesSinkOpen() {
        val sink = ByteArrayOutputStream()
        val stream = Base64OutputStream(sink, true, 4, "\r\n".toByteArray())
        stream.write('a'.code)
        stream.flush()
        assertThat(sink.size()).isEqualTo(0)
        stream.write("bcde".toByteArray())
        stream.close()
        stream.close()
        sink.write('!'.code)
        assertThat(sink.toString("US-ASCII")).isEqualTo("YWJj\r\nZGU=\r\n!")
    }

    @Test fun decodingIgnoresNoiseAndPreservesPartialChunks() {
        val sink = ByteArrayOutputStream()
        val stream = Base64OutputStream(sink, false)
        for (piece in listOf("Y", "? W", "J", "\r\nj", "Z", "G", "U", "=trailing")) {
            stream.write(piece.toByteArray())
            stream.flush()
        }
        stream.close()
        assertThat(sink.toString("US-ASCII")).isEqualTo("abcde")
    }

    @Test fun failureInUnderlyingWriteDoesNotReplayAnAlreadyConsumedBlock() {
        var failOnce = true
        val sink = object : ByteArrayOutputStream() {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (failOnce) {
                    failOnce = false
                    super.write(bytes, offset, 1)
                    throw IOException("Synthetic short write")
                }
                super.write(bytes, offset, length)
            }
        }
        val stream = Base64OutputStream(sink, true, 0, byteArrayOf())
        assertFailure { stream.write("abc".toByteArray()) }.isInstanceOf<IOException>()
        stream.write("def".toByteArray())
        stream.close()
        assertThat(sink.toString("US-ASCII")).isEqualTo("YZGVm")
    }

    @Test fun reentrantSinkDoesNotOverwriteTheBlockBeingWritten() {
        lateinit var stream: Base64OutputStream
        var nested = false
        val sink = object : ByteArrayOutputStream() {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (!nested) {
                    nested = true
                    stream.write("def".toByteArray())
                }
                super.write(bytes, offset, length)
            }
        }
        stream = Base64OutputStream(sink, true, 0, byteArrayOf())
        stream.write("abc".toByteArray())
        stream.close()
        assertThat(sink.toString("US-ASCII")).isEqualTo("ZGVmYWJj")
    }
}
