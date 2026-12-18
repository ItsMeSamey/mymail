package app.smallthings.email.legacy.storage.messages

import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.compat.legacy.mailstore.CreateFolderInfo
import app.smallthings.email.compat.legacy.mailstore.FolderSettings
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.storage.RobolectricTest
import app.smallthings.email.feature.account.AccountIdFactory
import org.junit.After
import org.junit.Before
import org.junit.Test

class CreateFolderOperationsTest : RobolectricTest() {

    private val accountId = AccountIdFactory.create()
    private lateinit var sqliteDatabase: SQLiteDatabase
    private lateinit var createFolderOperations: CreateFolderOperations

    @Before
    fun setUp() {
        sqliteDatabase = createDatabase()
        val lockableDatabase = createLockableDatabaseMock(sqliteDatabase)
        createFolderOperations = CreateFolderOperations(lockableDatabase, accountId)
    }

    @After
    fun tearDown() {
        sqliteDatabase.close()
    }

    @Test
    fun `create single folder`() {
        createFolderOperations.createFolders(
            listOf(
                CreateFolderInfo(
                    serverId = "archived_messages",
                    name = "Archive",
                    type = FolderType.ARCHIVE,
                    settings = FolderSettings(
                        visibleLimit = 10,
                        isVisible = true,
                        isSyncEnabled = false,
                        isNotificationsEnabled = true,
                        isPushEnabled = false,
                        inTopGroup = true,
                    ),
                ),
            ),
        )

        val folders = sqliteDatabase.readFolders()
        assertThat(folders).hasSize(1)
        val folder = folders.first()
        assertThat(folder.serverId).isEqualTo("archived_messages")
        assertThat(folder.name).isEqualTo("Archive")
        assertThat(folder.type).isEqualTo("archive")
        assertThat(folder.visibleLimit).isEqualTo(10)
        assertThat(folder.visible).isEqualTo(1)
        assertThat(folder.syncEnabled).isEqualTo(0)
        assertThat(folder.notificationsEnabled).isEqualTo(1)
        assertThat(folder.pushEnabled).isEqualTo(0)
        assertThat(folder.inTopGroup).isEqualTo(1)
    }

    @Test
    fun `create multiple folders`() {
        createFolderOperations.createFolders(
            listOf(
                createCreateFolderInfo(serverId = "folder1", name = "Inbox"),
                createCreateFolderInfo(serverId = "folder2", name = "Sent"),
                createCreateFolderInfo(serverId = "folder3", name = "Trash"),
            ),
        )

        val folders = sqliteDatabase.readFolders()
        assertThat(folders).hasSize(3)
        assertThat(folders.map { it.serverId to it.name }.toSet()).isEqualTo(
            setOf(
                "folder1" to "Inbox",
                "folder2" to "Sent",
                "folder3" to "Trash",
            ),
        )
    }

    @Test
    fun `provider labels are transformed once while exact server ids survive statement reuse`() {
        val names = listOf("[Gmail]/A/[Google Mail]/B", "[Google [Gmail]/Mail]/X")
        createFolderOperations.createFolders(names.map { createCreateFolderInfo(it, it) })
        val rows = sqliteDatabase.readFolders().associate { it.serverId to it.name }
        assertThat(rows[names[0]]).isEqualTo("A/B")
        assertThat(rows[names[1]]).isEqualTo("[Google Mail]/X")
    }

    fun createCreateFolderInfo(serverId: String, name: String): CreateFolderInfo {
        return CreateFolderInfo(
            serverId = serverId,
            name = name,
            type = FolderType.REGULAR,
            settings = FolderSettings(
                visibleLimit = 25,
                isVisible = true,
                isSyncEnabled = false,
                isNotificationsEnabled = false,
                isPushEnabled = false,
                inTopGroup = false,
            ),
        )
    }
}
