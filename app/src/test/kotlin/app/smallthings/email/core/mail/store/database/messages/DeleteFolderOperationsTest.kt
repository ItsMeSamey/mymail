package app.smallthings.email.legacy.storage.messages

import android.database.sqlite.SQLiteDatabase
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.extracting
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import app.smallthings.email.legacy.storage.RobolectricTest
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock

class DeleteFolderOperationsTest : RobolectricTest() {
    private val messagePartDirectory = createRandomTempDirectory()
    private lateinit var fixture: AttachmentDatabaseFixture
    private lateinit var sqliteDatabase: SQLiteDatabase
    private lateinit var deleteFolderOperations: DeleteFolderOperations

    @Before
    fun setUp() {
        fixture = AttachmentDatabaseFixture(messagePartDirectory)
        sqliteDatabase = fixture.sqlite
        val lockableDatabase = fixture.database
        val attachmentFileManager = AttachmentFileManager(fixture.files, mock())
        deleteFolderOperations = DeleteFolderOperations(lockableDatabase, attachmentFileManager)
    }

    @After
    fun tearDown() {
        fixture.close()
    }

    @Test
    fun `delete folder should remove message part files`() {
        createFolderWithMessage("delete", "message1")
        val messagePartId = createFolderWithMessage("retain", "message2")

        deleteFolderOperations.deleteFolders(listOf("delete"))

        val folders = sqliteDatabase.readFolders()
        assertThat(folders).hasSize(1)
        assertThat(folders.first().serverId).isEqualTo("retain")

        val messages = sqliteDatabase.readMessages()
        assertThat(messages).hasSize(1)
        assertThat(messages.first().uid).isEqualTo("message2")

        val messagePartFiles = messagePartDirectory.listFiles()
        assertThat(messagePartFiles).isNotNull()
            .extracting { it.name }.containsExactly(messagePartId.toString())
    }

    @Test
    fun `outer rollback retains all removed folder messages and bytes`() {
        val first = createFolderWithMessage("first", "one")
        val second = createFolderWithMessage("second", "two")
        val firstFile = File(messagePartDirectory, first.toString()).apply { writeText("first body") }
        val secondFile = File(messagePartDirectory, second.toString()).apply { writeText("second body") }

        assertThrows(IllegalStateException::class.java) {
            fixture.database.execute<Unit>(true) {
                deleteFolderOperations.deleteFolders(listOf("first", "second"))
                assertThat(sqliteDatabase.readFolders()).hasSize(0)
                assertThat(firstFile.readText()).isEqualTo("first body")
                assertThat(secondFile.readText()).isEqualTo("second body")
                error("Synthetic outer rollback")
            }
        }

        assertThat(sqliteDatabase.readFolders()).hasSize(2)
        assertThat(sqliteDatabase.readMessages()).hasSize(2)
        assertThat(firstFile.readText()).isEqualTo("first body")
        assertThat(secondFile.readText()).isEqualTo("second body")

        deleteFolderOperations.deleteFolders(listOf("first", "second"))
        assertThat(sqliteDatabase.readMessages()).hasSize(0)
        assertFalse(firstFile.exists())
        assertFalse(secondFile.exists())
    }

    @Test
    fun `cleanup preserves a numeric file whose part ID has a new live owner`() {
        val partId = createFolderWithMessage("original", "one")
        val file = File(messagePartDirectory, partId.toString())
        fixture.database.execute(true) { db ->
            deleteFolderOperations.deleteFolders(listOf("original"))
            // Exercise the committed ownership check as if a separate writer won the race.
            val reusedId = db.createMessagePart(dataLocation = DataLocation.ON_DISK, directory = messagePartDirectory)
            assertThat(reusedId).isEqualTo(partId)
            val folder = db.createFolder(serverId = "successor")
            db.createMessage(folderId = folder, uid = "two", messagePartId = reusedId)
            file.writeText("successor bytes")
        }

        assertThat(sqliteDatabase.readMessages().single().uid).isEqualTo("two")
        assertThat(file.readText()).isEqualTo("successor bytes")
    }

    @Test
    fun `remote refresh never deletes a local-only name collision`() {
        val local = sqliteDatabase.createFolder(serverId = "same", isLocalOnly = true)
        sqliteDatabase.createMessage(folderId = local, uid = "keep")
        val remotePart = createFolderWithMessage("same", "remote")
        deleteFolderOperations.deleteFolders(listOf("same"))
        assertThat(sqliteDatabase.readMessages().single().uid).isEqualTo("keep")
        assertFalse(File(messagePartDirectory, remotePart.toString()).exists())
    }

    @Test
    fun `ambiguous remote mapping rolls back the preceding removal too`() {
        val first = createFolderWithMessage("first", "one")
        createFolderWithMessage("ambiguous", "two")
        createFolderWithMessage("ambiguous", "three")
        assertThrows(IllegalStateException::class.java) {
            deleteFolderOperations.deleteFolders(listOf("first", "ambiguous"))
        }
        assertThat(sqliteDatabase.readMessages()).hasSize(3)
        assertThat(File(messagePartDirectory, first.toString()).isFile).isEqualTo(true)
    }

    private fun createFolderWithMessage(folderServerId: String, messageServerId: String): Long {
        val folderId = sqliteDatabase.createFolder(serverId = folderServerId, isLocalOnly = false)
        val messagePartId = sqliteDatabase.createMessagePart(dataLocation = 2, directory = messagePartDirectory)
        sqliteDatabase.createMessage(folderId = folderId, uid = messageServerId, messagePartId = messagePartId)

        return messagePartId
    }
}
