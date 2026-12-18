package app.smallthings.email.legacy.mail.filter

import app.smallthings.email.backend.SmtpStatusBackend
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream

/** One wire-ready block per sink write. Only the transport sends the terminating dot. */
internal class SmtpBodyOutputStream(sink: OutputStream) : FilterOutputStream(sink) {
    private val frame = ByteArray(LINE + 3 * (LINE + BLOCK) + 4)
    private var cursor = 0
    private var count = 0

    override fun write(b: Int) {
        if (count < 0) throw IOException("SMTP body write failed")
        frame[LINE + count] = b.toByte()
        count++
        if (count == BLOCK) drain(CHUNK)
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (offset < 0 || length < 0 || offset > buffer.size - length) throw IndexOutOfBoundsException()
        if (count < 0) throw IOException("SMTP body write failed")
        var pos = offset
        val end = offset + length
        while (pos < end) {
            val take = minOf(BLOCK - count, end - pos)
            buffer.copyInto(frame, LINE + count, pos, pos + take)
            pos += take
            count += take
            if (count == BLOCK) drain(CHUNK)
        }
    }

    override fun flush() {
        drain(FLUSH)
    }

    fun finish() {
        drain(FINISH)
    }

    private fun drain(mode: Int) {
        if (count < 0) throw IOException("SMTP body write failed")
        val input = count
        count = -1 // Never replay a failed or partial write.
        val result = SmtpStatusBackend.bodyV2(frame, input, cursor, mode)
        val size = result.toInt()
        if (size !in 0..(frame.size - LINE)) throw IOException("Unable to encode SMTP body")
        cursor = (result ushr 32).toInt()
        if (size > 0) out.write(frame, LINE, size)
        if (mode != CHUNK) out.flush()
        count = 0
    }

    private companion object {
        const val LINE = 998
        const val BLOCK = 2048
        const val CHUNK = 0
        const val FLUSH = 1
        const val FINISH = 2
    }
}
