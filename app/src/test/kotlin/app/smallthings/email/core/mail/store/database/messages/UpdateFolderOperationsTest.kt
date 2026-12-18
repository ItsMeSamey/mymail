package app.smallthings.email.legacy.storage.messages

import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.compat.legacy.mailstore.FolderSetting
import app.smallthings.email.compat.legacy.mailstore.MoreMessages
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.none
import assertk.assertions.prop
import app.smallthings.email.legacy.storage.RobolectricTest
import app.smallthings.email.legacy.logging.Log
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.api.FolderDetails
import app.smallthings.email.feature.mail.folder.api.data.repository.PartialUpdatableFolderDetails
import app.smallthings.email.feature.mail.folder.FolderType
import org.junit.After
import org.junit.Before
import org.junit.Test

class UpdateFolderOperationsTest : RobolectricTest() {
    private lateinit var sqliteDatabase: SQLiteDatabase
    private lateinit var updateFolderOperations: UpdateFolderOperations

    @Before
    fun setUp() {
        Log.logger = TestLogger()
        sqliteDatabase = createDatabase()
        val lockableDatabase = createLockableDatabaseMock(sqliteDatabase)
        updateFolderOperations = UpdateFolderOperations(lockableDatabase, "synthetic")
    }

    @After
    fun tearDown() {
        sqliteDatabase.close()
    }

    @Test
    fun `folder setting revision covers native edits deletion reuse local restrictions and rollback`() {
        val directory = java.nio.file.Files.createTempDirectory("folder-setting-store").toFile()
        val fixture = AttachmentDatabaseFixture(directory)
        try {
            val db = fixture.sqlite
            val owner = UpdateFolderOperations(fixture.database, "synthetic")
            val id = db.createFolder(serverId = "synthetic", isLocalOnly = false, visible = true, syncEnabled = false)
            val original = checkNotNull(owner.folderSettingSnapshot(id))
            assertThat(original.values.keys).isEqualTo(FolderSetting.entries.toSet())
            val written = checkNotNull(owner.setFolderSettingIfCurrent(id, original.revision, FolderSetting.SYNC, true) {
                check(db.inTransaction())
            })
            assertThat(written.changed).isEqualTo(true)
            assertThat(written.snapshot.values[FolderSetting.VISIBLE]).isEqualTo(true)
            assertThat(written.snapshot.values[FolderSetting.SYNC]).isEqualTo(true)
            assertThat(written.snapshot.revision != original.revision).isEqualTo(true)
            val unchanged = checkNotNull(owner.setFolderSettingIfCurrent(id, written.snapshot.revision, FolderSetting.SYNC, true) {})
            assertThat(unchanged.changed).isEqualTo(false)
            assertThat(unchanged.snapshot).isEqualTo(written.snapshot)

            owner.patchFolderSettings(PartialUpdatableFolderDetails(id, visible = false))
            val concurrent = checkNotNull(owner.folderSettingSnapshot(id))
            assertThat(owner.setFolderSettingIfCurrent(id, written.snapshot.revision, FolderSetting.SYNC, false) {
                error("stale request reached admission")
            } == null).isEqualTo(true)
            org.junit.Assert.assertThrows(IllegalStateException::class.java) {
                owner.setFolderSettingIfCurrent(id, concurrent.revision, FolderSetting.SYNC, false) { error("revoked") }
            }
            assertThat(owner.folderSettingSnapshot(id)).isEqualTo(concurrent)
            db.execSQL("DELETE FROM folders WHERE id=?", arrayOf(id))
            val replacement = db.createFolder(serverId = "synthetic", isLocalOnly = false, visible = false, syncEnabled = true)
            assertThat(replacement).isEqualTo(id)
            assertThat(owner.setFolderSettingIfCurrent(id, concurrent.revision, FolderSetting.SYNC, false) {
                error("reused folder reached admission")
            } == null).isEqualTo(true)

            val local = db.createFolder(isLocalOnly = true)
            val localSettings = checkNotNull(owner.folderSettingSnapshot(local))
            assertThat(localSettings.values.keys).isEqualTo(setOf(FolderSetting.VISIBLE, FolderSetting.IN_TOP_GROUP))
            assertThat(owner.setFolderSettingIfCurrent(local, localSettings.revision, FolderSetting.PUSH, true) {
                error("unsupported local action reached admission")
            } == null).isEqualTo(true)
            org.junit.Assert.assertThrows(IllegalStateException::class.java) {
                owner.setFolderSettingIfCurrent(local, localSettings.revision, FolderSetting.VISIBLE, false) {
                    db.execSQL("UPDATE folders SET name='concurrent' WHERE id=?", arrayOf(local))
                }
            }
            assertThat(owner.folderSettingSnapshot(local)).isEqualTo(localSettings)
        } finally {
            fixture.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun `change folder`() {
        sqliteDatabase.createFolder(serverId = "folder1", name = "Old", type = "REGULAR", isLocalOnly = false)
        sqliteDatabase.createFolder(serverId = "folder1", name = "Local", type = "drafts", isLocalOnly = true)

        updateFolderOperations.changeFolder("folder1", "New", FolderType.TRASH)

        val rows = sqliteDatabase.readFolders()
        assertThat(rows.single { it.name == "Local" }.type).isEqualTo("drafts")
        val folder = rows.single { it.name == "New" }
        assertThat(folder.serverId).isEqualTo("folder1")
        assertThat(folder.name).isEqualTo("New")
        assertThat(folder.type).isEqualTo("trash")
    }

    @Test
    fun `update folder settings`() {
        val folderId = sqliteDatabase.createFolder(
            inTopGroup = false,
            visible = false,
            syncEnabled = false,
            notificationsEnabled = false,
            pushEnabled = false,
        )

        updateFolderOperations.updateFolderSettings(
            FolderDetails(
                folder = Folder(
                    id = folderId,
                    name = "irrelevant",
                    type = FolderType.REGULAR,
                    isLocalOnly = false,
                ),
                isInTopGroup = true,
                isVisible = true,
                isSyncEnabled = true,
                isNotificationsEnabled = true,
                isPushEnabled = true,
            ),
        )

        val folder = sqliteDatabase.readFolders().first()
        assertThat(folder.id).isEqualTo(folderId)
        assertThat(folder.inTopGroup).isEqualTo(1)
        assertThat(folder.visible).isEqualTo(1)
        assertThat(folder.syncEnabled).isEqualTo(1)
        assertThat(folder.notificationsEnabled).isEqualTo(1)
        assertThat(folder.pushEnabled).isEqualTo(1)
    }

    @Test
    fun `one folder patch commits all supplied toggles or none`() {
        val id = sqliteDatabase.createFolder(isLocalOnly = false, visible = false, inTopGroup = true)
        val change = PartialUpdatableFolderDetails(id, syncEnabled = true, visible = true, notificationsEnabled = true)
        val original = sqliteDatabase.readFolders().single()
        assertThat(updateFolderOperations.patchFolderSettings(PartialUpdatableFolderDetails(id))).isEqualTo(false)
        sqliteDatabase.execSQL("CREATE TRIGGER reject_sync BEFORE UPDATE OF notifications_enabled ON folders " +
            "BEGIN SELECT RAISE(ABORT, 'synthetic failure'); END")
        org.junit.Assert.assertThrows(android.database.sqlite.SQLiteException::class.java) {
            updateFolderOperations.patchFolderSettings(change)
        }
        assertThat(sqliteDatabase.readFolders().single()).isEqualTo(original)
        sqliteDatabase.execSQL("DROP TRIGGER reject_sync")
        assertThat(updateFolderOperations.patchFolderSettings(change)).isEqualTo(true)
        val updated = original.copy(syncEnabled = 1, visible = 1, notificationsEnabled = 1)
        assertThat(sqliteDatabase.readFolders().single()).isEqualTo(updated)
        sqliteDatabase.execSQL("UPDATE folders SET account_id='other' WHERE id=$id")
        org.junit.Assert.assertThrows(IllegalStateException::class.java) {
            updateFolderOperations.patchFolderSettings(change.copy(visible = false))
        }
        assertThat(sqliteDatabase.readFolders().single().visible).isEqualTo(1)
    }

    @Test
    fun `update visible setting`() {
        val folderId = sqliteDatabase.createFolder(visible = true)

        updateFolderOperations.patchFolderSettings(PartialUpdatableFolderDetails(folderId, visible = false))

        val folder = sqliteDatabase.readFolders().first()
        assertThat(folder.id).isEqualTo(folderId)
        assertThat(folder.visible).isEqualTo(0)
    }

    @Test
    fun `update sync setting`() {
        val folderId = sqliteDatabase.createFolder(syncEnabled = true)

        updateFolderOperations.patchFolderSettings(PartialUpdatableFolderDetails(folderId, syncEnabled = false))

        val folder = sqliteDatabase.readFolders().first()
        assertThat(folder.id).isEqualTo(folderId)
        assertThat(folder.syncEnabled).isEqualTo(0)
    }

    @Test
    fun `update push class`() {
        val folderId = sqliteDatabase.createFolder(pushEnabled = true)

        updateFolderOperations.setPushEnabled(folderId = folderId, enable = false)

        val folder = sqliteDatabase.readFolders().first()
        assertThat(folder.id).isEqualTo(folderId)
        assertThat(folder.pushEnabled).isEqualTo(0)
    }

    @Test
    fun `update notifications setting`() {
        val folderId = sqliteDatabase.createFolder(notificationsEnabled = false)

        updateFolderOperations.patchFolderSettings(PartialUpdatableFolderDetails(folderId, notificationsEnabled = true))

        val folder = sqliteDatabase.readFolders().first()
        assertThat(folder.id).isEqualTo(folderId)
        assertThat(folder.notificationsEnabled).isEqualTo(1)
    }

    @Test
    fun `update more messages state`() {
        val folderId = sqliteDatabase.createFolder(moreMessages = "unknown")

        updateFolderOperations.setMoreMessages(folderId = folderId, moreMessages = MoreMessages.TRUE)

        val folder = sqliteDatabase.readFolders().first()
        assertThat(folder.id).isEqualTo(folderId)
        assertThat(folder.moreMessages).isEqualTo("true")
    }

    @Test
    fun `publish timestamp and status in one update`() {
        val folderId = sqliteDatabase.createFolder(lastUpdated = 23, status = "stale")

        updateFolderOperations.recordSync(folderId = folderId, timestamp = 42, status = null)

        val folder = sqliteDatabase.readFolders().first()
        assertThat(folder.id).isEqualTo(folderId)
        assertThat(folder.lastUpdated).isEqualTo(42)
        assertThat(folder.status).isEqualTo(null)
    }

    @Test
    fun `update folder status`() {
        val folderId = sqliteDatabase.createFolder(status = null)

        updateFolderOperations.setStatus(folderId = folderId, status = "Sync error")

        val folder = sqliteDatabase.readFolders().first()
        assertThat(folder.id).isEqualTo(folderId)
        assertThat(folder.status).isEqualTo("Sync error")
    }

    @Test
    fun `update visible limit`() {
        val folderId = sqliteDatabase.createFolder(visibleLimit = 10)

        updateFolderOperations.setVisibleLimit(folderId = folderId, visibleLimit = 25)

        val folder = sqliteDatabase.readFolders().first()
        assertThat(folder.id).isEqualTo(folderId)
        assertThat(folder.visibleLimit).isEqualTo(25)
    }

    @Test
    fun `disable push for all folders`() {
        sqliteDatabase.createFolder(pushEnabled = true)
        sqliteDatabase.createFolder(pushEnabled = false)

        updateFolderOperations.setPushDisabled()

        assertThat(sqliteDatabase.readFolders()).none {
            it.prop(FolderEntry::pushEnabled).isEqualTo(1)
        }
    }
}
