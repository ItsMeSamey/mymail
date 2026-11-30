package app.smallthings.email.legacy.mail.filter

import java.io.IOException
import java.io.OutputStream

/** Counts the bytes written without retaining them. */
open class CountingOutputStream : OutputStream() {
    private var byteCount = 0L

    open val count: Long
        get() = byteCount

    @Throws(IOException::class)
    override fun write(b: Int) {
        byteCount++
    }

    @Throws(IOException::class)
    override fun write(b: ByteArray?, off: Int, len: Int) {
        byteCount += len
    }

    @Throws(IOException::class)
    override fun write(b: ByteArray) {
        byteCount += b.size
    }
}
