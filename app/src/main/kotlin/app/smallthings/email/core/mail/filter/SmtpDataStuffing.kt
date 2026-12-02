package app.smallthings.email.legacy.mail.filter

import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream

class SmtpDataStuffing(out: OutputStream?) : FilterOutputStream(out) {
    private var state: Int = STATE_CRLF

    @Throws(IOException::class)
    override fun write(oneByte: Int) {
        if (oneByte == '\r'.code) {
            state = STATE_CR
        } else if ((state == STATE_CR) && (oneByte == '\n'.code)) {
            state = STATE_CRLF
        } else if ((state == STATE_CRLF) && (oneByte == '.'.code)) {
            // Read <CR><LF><DOT> so this line needs an additional period.
            super.write('.'.code)
            state = STATE_NORMAL
        } else {
            state = STATE_NORMAL
        }
        super.write(oneByte)
    }

    @Throws(IOException::class)
    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (offset < 0 || length < 0 || offset > buffer.size - length) throw IndexOutOfBoundsException()
        val end = offset + length
        var first = offset
        while (first < end) {
            val byte = buffer[first].toInt()
            if (byte == '\r'.code || byte == '\n'.code || (state == STATE_CRLF && byte == '.'.code)) {
                write(byte)
                first++
            } else {
                // Within a line, periods are ordinary bytes. Only CR or LF can change the framing state.
                var next = first + 1
                while (next < end && buffer[next] != '\r'.code.toByte() && buffer[next] != '\n'.code.toByte()) next++
                state = STATE_NORMAL
                out.write(buffer, first, next - first)
                first = next
            }
        }
    }

    companion object {
        private const val STATE_NORMAL = 0
        private const val STATE_CR = 1
        private const val STATE_CRLF = 2
    }
}
