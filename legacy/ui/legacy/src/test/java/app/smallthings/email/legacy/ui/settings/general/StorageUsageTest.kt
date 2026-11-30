package app.smallthings.email.legacy.ui.settings.general

import app.smallthings.email.legacy.mailstore.StorageFilesProvider
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StorageUsageTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun countsDatabaseSidecarsAndNestedFilesInTheirOwnCategories() {
        val first = newStore("first")
        val second = newStore("second")
        first.getDatabaseFile().writeBytes(ByteArray(19))
        second.getDatabaseFile().writeBytes(ByteArray(23))
        temp.newFile("first.db-wal").writeBytes(ByteArray(7))
        temp.newFile("first.db-shm").writeBytes(ByteArray(11))
        temp.newFile("second.db-journal").writeBytes(ByteArray(13))
        val attachments = temp.newFolder("first.db_att", "nested")
        File(attachments, "1").writeBytes(ByteArray(31))
        val remoteImages = temp.newFolder("reader-images-v1")
        File(remoteImages, "image").writeBytes(ByteArray(17))
        temp.newFile("unrelated.db").writeBytes(ByteArray(101))

        val usage = runBlocking { readStorageUsage(listOf(first, second), remoteImages) }

        assertEquals(StorageUsage(mailDatabases = 73, attachments = 31, remoteImages = 17), usage)
    }

    @Test
    fun absentStorageCountsAsZeroWithoutCreatingFiles() {
        val store = newStore("inactive")
        val missingCache = File(temp.root, "reader-images-v1")

        val usage = runBlocking { readStorageUsage(listOf(store), missingCache) }

        assertEquals(StorageUsage(mailDatabases = 0, attachments = 0, remoteImages = 0), usage)
        assertEquals(emptyList<String>(), temp.root.list()?.toList())
    }

    @Test
    fun countsRepeatedRootsAndPhysicalFilesOnlyOnce() {
        val store = newStore("first")
        store.getDatabaseFile().writeBytes(ByteArray(19))
        val attachments = temp.newFolder("first.db_att")
        File(attachments, "attachment").writeBytes(ByteArray(31))
        val remoteImages = temp.newFolder("reader-images-v1")
        Files.createLink(File(remoteImages, "hard-link").toPath(), File(attachments, "attachment").toPath())
        Files.createSymbolicLink(File(remoteImages, "symbolic-link").toPath(), attachments.toPath())
        File(remoteImages, "image").writeBytes(ByteArray(17))

        val usage = runBlocking { readStorageUsage(listOf(store, store), remoteImages) }

        assertEquals(StorageUsage(mailDatabases = 19, attachments = 31, remoteImages = 17), usage)
    }

    @Test
    fun providerFailurePreservesMeasurementsForOtherCategories() {
        val workingStore = newStore("first")
        workingStore.getDatabaseFile().writeBytes(ByteArray(19))
        val store = object : StorageFilesProvider by workingStore {
            override fun getAttachmentDirectory(): File = throw IOException("Unavailable attachment directory")
        }
        val remoteImages = temp.newFolder("reader-images-v1")
        File(remoteImages, "image").writeBytes(ByteArray(17))

        val usage = runBlocking { readStorageUsage(listOf(store), remoteImages) }

        assertEquals(StorageUsage(mailDatabases = 19, attachments = null, remoteImages = 17), usage)
    }

    private fun newStore(name: String): StorageFilesProvider = object : StorageFilesProvider {
        override fun getDatabaseFile() = File(temp.root, "$name.db")
        override fun getAttachmentDirectory() = File(temp.root, "$name.db_att")
    }
}
