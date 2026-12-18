package app.smallthings.email.legacy.view

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderRasterTest {
    @Test
    fun sniffLeavesTheOriginalPositionIntactWithShortReadsAndEof() {
        val gif = "GIF89a".toByteArray(Charsets.US_ASCII)
        for (width in listOf(1, 2, 3, 16)) {
            val source = input(byteArrayOf(7, 8) + gif, width)
            assertEquals(7, source.read())
            assertEquals(8, source.read())
            assertEquals("image/gif", ReaderRaster.sniff(source))
            assertArrayEquals(gif, source.readBytes())
            val incomplete = input(gif.copyOf(5), width)
            assertNull(ReaderRaster.sniff(incomplete))
            assertArrayEquals(gif.copyOf(5), incomplete.readBytes())
        }
    }

    @Test
    fun declaredMimeKeepsAllMatchesButUntypedSniffUsesOriginalPrecedence() {
        val overlap = byteArrayOf(-1, -40, -1, 0) + "ftypavif".toByteArray(Charsets.US_ASCII)
        assertEquals("image/jpeg", ReaderRaster.sniff(input(overlap)))
        assertTrue(ReaderRaster.matches(input(overlap), "image/jpeg"))
        assertTrue(ReaderRaster.matches(input(overlap), "image/avif"))
        assertFalse(ReaderRaster.matches(input(overlap), "image/png"))
        assertFalse(ReaderRaster.matches(input(overlap), "IMAGE/AVIF"))
    }

    @Test
    fun onlyTheFullProbeCanElideLaterReads() {
        val full = object : BufferedInputStream(ByteArrayInputStream("GIF89a1234567890".toByteArray())) {
            var probes = 0
            override fun mark(readLimit: Int) {
                probes++
                super.mark(readLimit)
            }
        }
        assertEquals("image/gif", ReaderRaster.sniff(full))
        assertEquals(1, full.probes)

        val short = object : BufferedInputStream(ByteArrayInputStream("GIF89a".toByteArray())) {
            var probes = 0
            override fun mark(readLimit: Int) {
                probes++
                super.mark(readLimit)
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (probes > 1) throw IOException("Provider failed on the next probe")
                return super.read(buffer, offset, length)
            }
        }
        try {
            ReaderRaster.sniff(short)
            org.junit.Assert.fail("A GIF prefix must not skip the intervening failed JPEG probe")
        } catch (error: IOException) {
            assertEquals("Provider failed on the next probe", error.message)
        }
    }

    @Test
    fun avifMajorBrandsDoNotAdmitNewDeclaredMimeAliases() {
        val wire = byteArrayOf(0, 0, 0, 28) + "ftypavis".toByteArray(Charsets.US_ASCII)
        assertTrue(ReaderRaster.matches(input(wire), "image/avif"))
        for (mime in listOf("image/avif-sequence", "image/heif", "image/heic")) {
            val original = input(wire, 1)
            assertFalse(ReaderRaster.matches(original, mime))
            assertArrayEquals(wire, original.readBytes())
        }
        assertNull(ReaderRaster.sniff(input(byteArrayOf(0, 0, 0, 28) + "ftypheic".toByteArray(Charsets.US_ASCII))))
    }

    private fun input(bytes: ByteArray, width: Int = 16): BufferedInputStream =
        object : BufferedInputStream(ByteArrayInputStream(bytes)) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                super.read(buffer, offset, minOf(width, length))
        }
}
