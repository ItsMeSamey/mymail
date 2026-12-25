package app.smallthings.email.legacy.view

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReplacedCacheEntryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun corruptOlderHandlePreservesGoodReplacement() {
        val root = temp.newFolder()
        val url = "https://fixtures.invalid/replacement.png"
        val original = byteArrayOf(9, 10, 11, 12)
        val replacement = byteArrayOf(13, 14, 15, 16)
        ReaderImageCache(root, 1024).use { cache ->
            fun store(payload: ByteArray) {
                cache.writer("a", url, "image/png", payload.size.toLong())!!.use { writer ->
                    assertTrue(writer.append(payload, 0, payload.size))
                    assertTrue(writer.finish { true })
                }
            }
            store(original)
            var reported = 0
            cache.read("a", url) { reported++ }!!.stream.use { older ->
                assertEquals(9, older.read())
                val data = File(root, "entries").listFiles()!!.single { it.name.endsWith(".0") }
                RandomAccessFile(data, "rw").use { file ->
                    file.seek(file.length() - 1)
                    file.write(99)
                }
                store(replacement)
                try {
                    older.readBytes()
                    fail("Old bytes no longer match their recorded digest")
                } catch (_: IOException) { }
                assertEquals(1, reported)
                assertArrayEquals(replacement, cache.read("a", url)!!.stream.use { it.readBytes() })
            }
        }
        ReaderImageCache(root, 1024).use { cache ->
            assertArrayEquals(replacement, cache.read("a", url)!!.stream.use { it.readBytes() })
        }
    }
}
