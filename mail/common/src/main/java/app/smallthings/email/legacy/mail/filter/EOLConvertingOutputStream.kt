package app.smallthings.email.legacy.mail.filter

import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream

open class EOLConvertingOutputStream(sink: OutputStream?) : FilterOutputStream(sink) {
    private var lastByte = 0
    private var ignoreLf = false

    @Throws(IOException::class)
    override fun write(b: Int) {
        if (b == '\n'.code && ignoreLf) {
            ignoreLf = false
            return
        }
        if (b == '\n'.code && lastByte != '\r'.code) {
            writeByte('\r'.code)
        } else if (b != '\n'.code && lastByte == '\r'.code) {
            writeByte('\n'.code)
        }
        writeByte(b)
        ignoreLf = false
    }

    @Throws(IOException::class)
    override fun flush() {
        completeCrLf()
        super.flush()
    }

    @Throws(IOException::class)
    open fun endWithCrLfAndFlush() {
        completeCrLf()
        if (lastByte != '\n'.code) {
            writeByte('\r'.code)
            writeByte('\n'.code)
        }
        super.flush()
    }

    private fun completeCrLf() {
        if (lastByte == '\r'.code) {
            writeByte('\n'.code)
            // A following LF belongs to the line ending completed by this flush.
            ignoreLf = true
        }
    }

    private fun writeByte(b: Int) {
        super.write(b)
        lastByte = b
    }
}
