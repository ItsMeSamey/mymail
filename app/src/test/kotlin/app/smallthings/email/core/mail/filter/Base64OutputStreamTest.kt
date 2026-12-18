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

    @Test fun attachmentBlocksPreserveSplitLinesPaddingAndTheFinalSeparator() {
        for (size in listOf(0, 57, 58, 57 * 144, 57 * 144 + 1, 65537)) {
            val input = ByteArray(size) { (it * 31).toByte() }
            val expected = java.util.Base64.getMimeEncoder().encodeToString(input) +
                (if (size > 0 && size % 57 == 0) "\r\n" else "") + "\r\n"
            for (prefix in 0..56) {
                val sink = ByteArrayOutputStream()
                val stream = Base64OutputStream(sink)
                var at = minOf(prefix, size)
                stream.write(input, 0, at)
                stream.flush()
                while (at < size) {
                    val count = minOf(8192, size - at)
                    stream.write(input, at, count)
                    at += count
                }
                stream.close()
                assertThat(sink.toString("US-ASCII")).isEqualTo(expected)
            }
        }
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

    @Test fun separatorIsCopiedAndRoundedToAWholeNumberOfQuartets() {
        val separator = "!".toByteArray()
        val sink = ByteArrayOutputStream()
        val stream = Base64OutputStream(sink, true, 5, separator)
        separator[0] = '?'.code.toByte()
        stream.write("abcde".toByteArray())
        stream.write('f'.code)
        stream.close()
        assertThat(sink.toString("US-ASCII")).isEqualTo("YWJjZGVm!!")
        assertFailure { Base64OutputStream(sink, false, 0, "=".toByteArray()) }
            .isInstanceOf<IllegalArgumentException>()
    }

    @Test fun reusedSinkBufferMayBecomeTheNextInputButNeverTheSameOutput() {
        val blocks = mutableListOf<ByteArray>()
        val sink = object : ByteArrayOutputStream() {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                blocks.add(bytes)
                super.write(bytes, offset, length)
            }
        }
        val stream = Base64OutputStream(sink, true, 0, byteArrayOf())
        stream.write("abc".toByteArray())
        stream.write("def".toByteArray())
        assertThat(blocks[0] === blocks[1]).isEqualTo(true)
        stream.write(blocks[1], 0, 3)
        stream.close()
        assertThat(blocks[1] === blocks[2]).isEqualTo(false)
        assertThat(sink.toString("US-ASCII")).isEqualTo("YWJjZGVmWkdW")
    }

    @Test fun finalPacketIsStagedBeforeVirtualFlushAndNeverReplayedAfterFailure() {
        val sink = object : ByteArrayOutputStream() {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                super.write(bytes, offset, 1)
                throw IOException("Synthetic final write failure")
            }
        }
        var defer = true
        val stream = object : Base64OutputStream(sink) {
            override fun flush() { if (!defer) super.flush() }
        }
        stream.write('a'.code)
        stream.close()
        assertThat(sink.size()).isEqualTo(0)
        defer = false
        assertFailure { stream.flush() }.isInstanceOf<IOException>()
        stream.close()
        assertThat(sink.toString("US-ASCII")).isEqualTo("Y")
    }

    @Test fun oneShotLegacyDecodeKeepsTheFirstPaddingAndUnpaddedTailRules() {
        assertThat(Base64.decode("Y? WJ\r\njZGU=more")).isEqualTo("abcde")
        assertThat(Base64.decode("YQ")).isEqualTo("")
        assertThat(Base64.decode("YQ=")).isEqualTo("a")
    }
}
