package app.smallthings.email.legacy.view

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReaderImageCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private val url = "https://fixtures.invalid/image.png?fixture=synthetic"
    private val bytes = ByteArray(32) { it.toByte() }
    private fun ReaderImageCache.put(message: String) =
        store(message, url, "image/png", bytes.size.toLong(), bytes.inputStream()) { true }

    private fun ReaderImageCache.data(message: String, image: String = url): ByteArray? =
        read(message, image)?.let {
            assertEquals("image/png", it.mimeType)
            it.stream.use { stream -> stream.readBytes() }
        }

    private fun ReaderImageCache.store(
        message: String, url: String, type: String, length: Long?, input: InputStream, current: () -> Boolean,
    ): Boolean {
        val writer = writer(message, url, type, length) ?: return false
        return writer.use {
            try {
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (!current() || !writer.append(buffer, 0, n)) return false
                }
                writer.finish(current)
            } catch (_: IOException) { false }
        }
    }

    @Test fun selectedRemovalUsesCurrentContentAndRejectsActiveWriters() {
        ReaderImageCache(temp.newFolder(), 1024).use { cache ->
            assertTrue(cache.put("first"))
            val original = cache.pageEntries(null, 1).single()
            assertEquals(65L, original.bytes)
            assertTrue(cache.put("second"))
            val firstPage = cache.pageEntries(null, 1).single()
            val nextPage = cache.pageEntries(firstPage.key, 1).single()
            assertTrue(firstPage.key < nextPage.key)
            val writer = cache.writer("first", url, "image/png", 1)!!
            assertFalse(cache.removeEntry(original.id))
            assertTrue(writer.append(byteArrayOf(17), 0, 1))
            assertTrue(writer.finish { true })
            assertFalse(cache.removeEntry(original.id))
            val fresh = cache.pageEntries(null, 10).single { it.key == original.key }
            assertTrue(cache.removeEntry(fresh.id))
            assertFalse(cache.removeEntry(fresh.id))
            assertNull(cache.data("first"))
            assertArrayEquals(bytes, cache.data("second"))
        }
    }

    @Test fun browsingCommittedImagesDoesNotRunStagingRecoveryOrTrim() {
        val root = temp.newFolder()
        ReaderImageCache(root, 1024).use { cache -> assertTrue(cache.put("cached")) }
        val pending = File(root, "pending/staged.tmp").apply { writeBytes(bytes) }
        ReaderImageCache(root, 40).use { reopened ->
            assertEquals(65L, reopened.pageEntries(null, 10).single().bytes)
            assertTrue(pending.isFile)
        }
    }

    @Test fun shrinkClosesPartialFilesAndPreventsStaleCommit() {
        val root = temp.newFolder()
        ReaderImageCache(root, 256).use { cache ->
            val writer = cache.writer("a", url, "image/png", null)!!
            assertTrue(writer.append(bytes, 0, bytes.size))
            assertTrue(File(root, "pending").listFiles()!!.isNotEmpty())
            cache.resize(66)
            assertTrue(File(root, "pending").listFiles()!!.isEmpty())
            assertFalse(writer.finish { true })
            assertTrue(cache.put("b"))
            assertNull(cache.data("a"))
        }
    }

    @Test fun failedUnlinkBlocksNewWritesUntilCleanupSucceeds() {
        val root = temp.newFolder()
        ReaderImageCache(root, 256).use { cache ->
            val writer = cache.writer("a", url, "image/png", null)!!
            assertTrue(writer.append(bytes, 0, bytes.size))
            val path = File(root, "pending").listFiles()!!.single()
            // Linux keeps the open descriptor valid. A non-empty replacement makes unlink fail deterministically.
            assertTrue(path.delete())
            assertTrue(path.mkdir())
            val child = File(path, "fixture")
            assertTrue(child.createNewFile())
            writer.close()
            assertNull(cache.writer("b", url, "image/png", null))
            try { cache.resize(100); fail("Unreclaimed staging must fail shrink") } catch (_: IOException) { }
            assertTrue(child.delete())
            assertTrue(cache.put("b"))
            assertFalse(path.exists())
            assertArrayEquals(bytes, cache.data("b"))
        }
    }

    @Test fun sameMessageSurvivesReopenAndRestart() {
        val folder = temp.newFolder()
        ReaderImageCache(folder, 1024).use {
            assertTrue(it.put("first"))
            assertArrayEquals(bytes, it.data("first"))
            assertNull(it.data("second"))
            assertNull(it.data("first", url + "2"))
        }
        ReaderImageCache(folder, 1024).use {
            assertArrayEquals(bytes, it.data("first"))
            assertFalse(File(folder, "entries/journal").readText().contains("fixtures.invalid"))
            it.clear()
            assertNull(it.data("first"))
        }
    }

    @Test fun closingOneResponsePreservesTheImageForOtherReadersAndRestart() {
        val folder = temp.newFolder()
        ReaderImageCache(folder, 1024).use { cache ->
            assertTrue(cache.put("a"))
            var invalidations = 0
            val retired = cache.read("a", url) { invalidations++ }!!.stream
            cache.read("a", url)!!.stream.use { selected ->
                assertEquals(0, retired.read())
                retired.close()
                try {
                    retired.read()
                    fail("The closed response should reject a late read")
                } catch (_: IOException) { }
                assertEquals(0, invalidations)
                assertArrayEquals(bytes, selected.readBytes())
            }
            assertArrayEquals(bytes, cache.data("a"))
        }
        ReaderImageCache(folder, 1024).use { assertArrayEquals(bytes, it.data("a")) }
    }

    @Test fun byteEvictionHonorsAccessAndSmallerRestartBudget() {
        val folder = temp.newFolder()
        ReaderImageCache(folder, 135).use {
            assertTrue(it.put("a"))
            assertTrue(it.put("b"))
            assertNotNull(it.data("a"))
            assertTrue(it.put("c"))
            assertNull(it.data("b"))
            assertNotNull(it.data("c"))
            assertNotNull(it.data("a"))
        }
        ReaderImageCache(folder, 66).use {
            assertNull(it.data("c"))
            assertNotNull(it.data("a"))
            it.resize(42)
            assertNull(it.data("a"))
        }
    }

    @Test fun failedAndCorruptEntriesAreMisses() {
        val folder = temp.newFolder()
        ReaderImageCache(folder, 90).use {
            assertFalse(it.store("a", url, "image/png", 55, bytes.inputStream()) { true })
            assertFalse(it.store("a", url, "image/png", null, ByteArray(100).inputStream()) { true })
            assertFalse(it.store("a", url, "image/png", null, object : InputStream() {
                override fun read(): Int = throw IOException("synthetic failure")
            }) { true })
            assertFalse(it.store("a", url, "text/html", null, bytes.inputStream()) { true })
            assertNull(it.data("a"))
            assertTrue(it.put("a"))
            val entry = File(folder, "entries").listFiles()!!.single { file -> file.name.endsWith(".0") }
            RandomAccessFile(entry, "rw").use { file ->
                file.seek(file.length() - 1)
                file.write(0)
            }
            try { it.data("a"); fail("Corrupt stream") } catch (_: IOException) { }
            assertNull(it.data("a"))
            assertTrue(it.put("a"))
            assertArrayEquals(bytes, it.data("a"))
        }
    }

    @Test fun clearDuringWriteRetiresTheOldCommit() {
        ReaderImageCache(temp.newFolder(), 1024).use { cache ->
            val ready = CountDownLatch(1)
            val release = CountDownLatch(1)
            val pool = Executors.newSingleThreadExecutor()
            try {
                val input = object : java.io.ByteArrayInputStream(bytes) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        ready.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                        return super.read(b, off, len)
                    }
                }
                val first = pool.submit<Boolean> { cache.store("a", url, "image/png", null, input) { true } }
                assertTrue(ready.await(5, TimeUnit.SECONDS))
                assertFalse(cache.put("a"))
                assertNull(cache.data("a"))
                cache.clear()
                release.countDown()
                assertFalse(first.get(5, TimeUnit.SECONDS))
                assertNull(cache.data("a"))
                assertTrue(cache.put("a"))
            } finally {
                release.countDown()
                pool.shutdownNow()
            }
        }
    }
}
