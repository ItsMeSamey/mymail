package app.smallthings.email.compat.html.cleaner

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Test

class ProjectionRecordInteropTest {
    private val key = ProjectionRecord.Address("fixture", ByteArray(32) { it.toByte() })

    private fun legacy(bytes: ByteArray, span: Int, declared: Int = bytes.size): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(buffer)).use {
            it.writeInt(1)
            it.write(key.signature)
            it.writeByte(span)
            it.writeInt(declared)
            it.write(bytes)
        }
        return buffer.toByteArray()
    }

    @Test fun platformFramingAndIndependentMemberBoundaries() {
        val text = "hello\u0000\uD83C\uDF0A"
        val result = ReaderHtmlCache.ProjectionResult(text, true)
        val first = legacy(text.encodeToByteArray(), 1)
        val second = legacy("second".encodeToByteArray(), 0)
        val old = ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use {
                it.writeInt(0x52434e32)
                it.writeInt(first.size)
                it.write(first)
                it.write(second)
            }
        }.toByteArray()
        check(checkNotNull(ProjectionRecord.encode(key, result)).contentEquals(first))
        check(ProjectionRecord.combine(first, second).contentEquals(old))
        // Legacy RCW1 records prefix both HTML members with an optional layout.
        val replaced = byteArrayOf(82, 67, 87, 49, 0, 0, 0, 1, 4) + old
        check(ProjectionRecord.decode(replaced.inputStream(), key) == result)
        check(ProjectionRecord.decode(replaced.inputStream(), key, true)?.html == "second")
        val truncated = replaced.copyOf(9 + 8 + first.size)
        check(ProjectionRecord.decode(truncated.inputStream(), key) == result)
        check(ProjectionRecord.decode(truncated.inputStream(), key, true) == null)
    }

    @Test fun invalidAndTrailingDataMissWithoutLossyConversion() {
        fun decode(bytes: ByteArray) = ProjectionRecord.decode(bytes.inputStream(), key)
        check(decode(legacy(byteArrayOf(), 255)) == ReaderHtmlCache.ProjectionResult("", true))
        check(decode(legacy(byteArrayOf(1), 0, 0)) == null)
        check(decode(legacy(byteArrayOf(1), 0, 2)) == null)
        check(decode(legacy(byteArrayOf(-1), 0)) == null)
        check(decode(legacy(ByteArray(320 * 1024 + 1) { 65 }, 0)) == null)
        val first = legacy(byteArrayOf(42), 0)
        val stored = byteArrayOf(82, 67, 87, 49, 0, 0, 0, 1, 1) + first
        for (n in 0..9) check(decode(stored.copyOf(n)) == null)
        check(decode(byteArrayOf(82, 67, 87, 49, 0, 0, 0, 1, 2) + stored) == null)
    }
}
