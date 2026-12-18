package app.smallthings.email.legacy.mail.filter

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/** Single-reader transport window. IMAP lends the same bounded buffer to the Rust lexer. */
class PeekableInputStream @JvmOverloads constructor(
    private val source: InputStream,
    capacity: Int = 1,
) : FilterInputStream(source) {
    val window = ByteArray(capacity.also { require(it in 1..4096) })
    var position = 0
        private set
    private var end = 0

    @Throws(IOException::class)
    fun buffered(): Int = fillWindow(window.size)

    /** Bound read-ahead on a shared window without dropping bytes already received. */
    @Throws(IOException::class)
    fun buffered(maxRead: Int): Int {
        require(maxRead > 0)
        return fillWindow(minOf(window.size, maxRead))
    }

    private fun fillWindow(count: Int): Int {
        if (position == end) {
            val n = source.read(window, 0, count)
            if (n < 0) return 0
            if (n == 0) throw IOException("Empty transport read")
            position = 0
            end = n
        }
        return end - position
    }

    fun consume(count: Int) {
        require(count in 0..(end - position))
        position += count
    }

    @Throws(IOException::class)
    fun peek(): Int = if (buffered() == 0) -1 else window[position].toInt() and 255

    @Throws(IOException::class)
    override fun read(): Int = if (buffered() == 0) -1 else window[position++].toInt() and 255

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (offset < 0 || length < 0 || offset > buffer.size - length) throw IndexOutOfBoundsException()
        if (length == 0) return 0
        if (position == end) return source.read(buffer, offset, length)
        val n = minOf(end - position, length)
        window.copyInto(buffer, offset, position, position + n)
        position += n
        // Don't block waiting for bytes after an already buffered response.
        if (n == length || source.available() == 0) return n
        return n + source.read(buffer, offset + n, length - n).coerceAtLeast(0)
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray): Int = read(buffer, 0, buffer.size)

    @Throws(IOException::class)
    override fun skip(n: Long): Long {
        if (n <= 0) return 0
        val cached = minOf(n, (end - position).toLong())
        position += cached.toInt()
        return if (cached == n) n else cached + source.skip(n - cached)
    }

    @Throws(IOException::class)
    override fun available(): Int = minOf(Int.MAX_VALUE.toLong(), source.available().toLong() + (end - position)).toInt()

    override fun markSupported() = false

    override fun mark(readlimit: Int) = Unit

    @Throws(IOException::class)
    override fun reset(): Unit = throw IOException("mark/reset unsupported")
}
