package app.smallthings.email.legacy.mail.filter

import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream

open class LineWrapOutputStream(sink: OutputStream?, maxLineLength: Int) : FilterOutputStream(sink) {
    private val buffer = ByteArray(maxLineLength - 2)
    private var bufferStart = 0
    private var lineLength = 0
    private var endOfLastWord = 0

    @Throws(IOException::class)
    override fun write(b: Int) {
        if (lineLength == buffer.size) {
            if (endOfLastWord > 0) {
                out.write(buffer, bufferStart, endOfLastWord - bufferStart)
                out.writeLineEnding()
                bufferStart = 0
                // The line ending replaces the space between the two words.
                endOfLastWord++
                lineLength = buffer.size - endOfLastWord
                if (lineLength > 0) {
                    buffer.copyInto(buffer, startIndex = endOfLastWord, endIndex = buffer.size)
                }
                endOfLastWord = 0
            } else {
                out.write(buffer, bufferStart, buffer.size - bufferStart)
                out.writeLineEnding()
                lineLength = 0
                bufferStart = 0
            }
        }

        if (b == '\n'.code || b == '\r'.code) {
            if (lineLength > bufferStart) out.write(buffer, bufferStart, lineLength - bufferStart)
            out.write(b)
            lineLength = 0
            bufferStart = 0
            endOfLastWord = 0
        } else {
            if (b == ' '.code) endOfLastWord = lineLength
            buffer[lineLength] = b.toByte()
            lineLength++
        }
    }

    @Throws(IOException::class)
    override fun flush() {
        if (lineLength > bufferStart) {
            out.write(buffer, bufferStart, lineLength - bufferStart)
            bufferStart = if (lineLength == buffer.size) 0 else lineLength
            endOfLastWord = 0
        }
        out.flush()
    }
}

private val lineEnding = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte())

private fun OutputStream.writeLineEnding() = write(lineEnding)
