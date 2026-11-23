package app.smallthings.email.feature.mcp.storage

import app.smallthings.email.feature.mcp.protocol.McpJson
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Uses isolated temporary files only; never an installed app's authority or mail store. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [HostDirectoryOsShadow::class])
class DurableJsonFileTest {
    private lateinit var directory: File
    private lateinit var file: File
    @Before fun setUp() {
        // A shadow supplied through @Config is not registered in Robolectric's generated resetter list.
        HostDirectoryOsShadow.reset()
        directory = Files.createTempDirectory("email-mcp-durable-test").toFile()
        file = File(directory, "nested/authority.json")
    }
    @After fun tearDown() {
        try {
            assertEquals(0, HostDirectoryOsShadow.openDescriptorCount())
        } finally {
            HostDirectoryOsShadow.reset()
            if (this::directory.isInitialized) directory.deleteRecursively()
        }
    }

    private fun store(bytes: Int = 32_768, nodes: Int = 4096) = DurableJsonFile(file, bytes, nodes)

    @Test fun restartReadsCommittedPayloadAndRetainsUnicode() {
        val payload = mapOf("enabled" to true, "names" to listOf("Inbox", "\uD83D\uDCE7"))
        store().write(payload)
        assertEquals(payload, store().read())
        assertEquals(2, HostDirectoryOsShadow.successfulSyncCount())
        assertEquals(0, HostDirectoryOsShadow.openDescriptorCount())
    }

    @Test fun checksumMismatchFailsClosedWithoutDeletingEvidence() {
        store().write(mapOf("enabled" to false))
        val original = file.readText()
        file.writeText(original.replace("\"enabled\":false", "\"enabled\":true"))
        val corrupted = file.readBytes()
        val failed = store()
        assertThrows(McpStorageException::class.java) { failed.read() }
        assertArrayEquals(corrupted, file.readBytes())
        file.writeText(original)
        assertThrows(McpStorageException::class.java) { failed.read() }
        assertEquals(mapOf("enabled" to false), store().read())
    }

    @Test fun malformedAndUnknownEnvelopeFormatsAreNotReset() {
        file.parentFile!!.mkdirs()
        listOf("{", """{"format":2,"sha256":"bad","payload":{}}""").forEach { invalid ->
            file.writeText(invalid)
            assertThrows(McpStorageException::class.java) { store().read() }
            assertEquals(invalid, file.readText())
        }
    }

    @Test fun exactEnvelopeBudgetIncludesChecksumAndMetadata() {
        val payload = mapOf("body" to "a".repeat(100))
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(McpJson.encode(payload, canonical = true).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val bytes = McpJson.encode(mapOf("format" to 1, "sha256" to digest, "payload" to payload), canonical = true)
            .toByteArray(Charsets.UTF_8).size
        store(bytes).write(payload)
        assertEquals(payload, store(bytes).read())
        assertThrows(McpStorageException::class.java) { store(bytes - 1).write(payload) }
        assertEquals(payload, store(bytes).read())
    }

    @Test fun oversizeExistingFileFailsBeforeDecodeAndStaysInPlace() {
        file.parentFile!!.mkdirs()
        file.writeText("x".repeat(1025))
        assertThrows(McpStorageException::class.java) { store(bytes = 1024).read() }
        assertEquals(1025L, file.length())
    }

    @Test fun trustedJournalBudgetDecodesMoreNodesThanWireBudget() {
        val payload = mapOf("rows" to List(3000) { "row" })
        store(bytes = 64_000, nodes = 4000).write(payload)
        assertEquals(payload, store(bytes = 64_000, nodes = 4000).read())
        assertThrows(McpStorageException::class.java) { store(bytes = 64_000, nodes = 2048).read() }
    }

    @Test fun failedWriteLatchesUnavailableEvenIfFilesystemLaterRecovers() {
        // A regular file blocks creation of the required parent directory.
        file.parentFile!!.writeText("blocked")
        val failed = store()
        assertThrows(McpStorageException::class.java) { failed.write(mapOf("enabled" to true)) }
        file.parentFile!!.delete()
        assertThrows(McpStorageException::class.java) { failed.write(mapOf("enabled" to false)) }
        assertThrows(McpStorageException::class.java) { failed.read() }
    }

    @Test fun directorySyncRejectsAnOpenedRegularFile() {
        val regular = File(directory, "ordinary-file").apply { writeText("not a directory") }
        val sync = DurableJsonFile::class.java.getDeclaredMethod("syncDirectory", File::class.java)
            .apply { isAccessible = true }
        val failure = assertThrows(java.lang.reflect.InvocationTargetException::class.java) {
            sync.invoke(store(), regular)
        }
        assertTrue(failure.cause is McpStorageException)
        assertEquals(0, HostDirectoryOsShadow.successfulSyncCount())
        assertEquals(0, HostDirectoryOsShadow.openDescriptorCount())
    }

    @Test fun directorySyncFailureNeverAcknowledgesWriteAndClosesDescriptor() {
        file.parentFile!!.mkdirs()
        val failed = store()
        HostDirectoryOsShadow.failDirectorySync(true)
        try {
            assertThrows(McpStorageException::class.java) { failed.write(mapOf("enabled" to true)) }
            assertEquals(0, HostDirectoryOsShadow.successfulSyncCount())
            assertEquals(0, HostDirectoryOsShadow.openDescriptorCount())
        } finally {
            HostDirectoryOsShadow.failDirectorySync(false)
        }
        assertThrows(McpStorageException::class.java) { failed.read() }
        assertThrows(McpStorageException::class.java) { failed.write(mapOf("enabled" to false)) }
    }

    @Test fun missingStoreDoesNotCreateAnEnabledDefault() {
        assertNull(store().read())
        assertFalse(file.exists())
    }
}
