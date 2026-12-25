package app.smallthings.email.legacy.storage.messages

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.compat.core.android.common.database.getIntOrNull
import app.smallthings.email.compat.core.android.common.database.getLongOrNull
import app.smallthings.email.compat.core.android.common.database.getStringOrNull
import app.smallthings.email.compat.core.android.common.database.map
import app.smallthings.email.compat.legacy.mailstore.FolderSetting
import app.smallthings.email.compat.legacy.mailstore.MoreMessages
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.api.FolderDetails
import app.smallthings.email.feature.mail.folder.api.data.repository.PartialUpdatableFolderDetails
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mailstore.LocalStore
import app.smallthings.email.legacy.storage.RobolectricTest
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import assertk.assertions.none
import assertk.assertions.prop
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.After
import org.junit.Before
import org.junit.Test

/** Arbitrary local roles are fixture-only; production prepares typed roles as a set. */
internal fun LocalStore.createLocalFolder(name: String, type: FolderType): Long = database.execute(true) {
    it.createFolder(name = name, type = type.databaseValue, visibleLimit = 0, moreMessages = "false")
}

fun SQLiteDatabase.createFolder(
    name: String = "irrelevant",
    type: String = "regular",
    serverId: String? = null,
    isLocalOnly: Boolean = true,
    inTopGroup: Boolean = false,
    visible: Boolean = true,
    syncEnabled: Boolean = false,
    notificationsEnabled: Boolean = false,
    pushEnabled: Boolean = false,
    lastUpdated: Long = 0L,
    unreadCount: Int = 0,
    visibleLimit: Int = 25,
    status: String? = null,
    flaggedCount: Int = 0,
    moreMessages: String = "unknown",
): Long {
    val values = ContentValues().apply {
        put("name", name)
        put("type", type)
        put("server_id", serverId)
        put("local_only", isLocalOnly)
        put("top_group", inTopGroup)
        put("visible", visible)
        put("sync_enabled", syncEnabled)
        put("notifications_enabled", notificationsEnabled)
        put("push_enabled", pushEnabled)
        put("last_updated", lastUpdated)
        put("unread_count", unreadCount)
        put("visible_limit", visibleLimit)
        put("status", status)
        put("flagged_count", flaggedCount)
        put("more_messages", moreMessages)
    }

    return insert("folders", null, values)
}

fun SQLiteDatabase.readFolders(): List<FolderEntry> {
    val cursor = rawQuery("SELECT * FROM folders", null)
    return cursor.use {
        cursor.map {
            FolderEntry(
                id = cursor.getLongOrNull("id"),
                name = cursor.getStringOrNull("name"),
                type = cursor.getStringOrNull("type"),
                serverId = cursor.getStringOrNull("server_id"),
                isLocalOnly = cursor.getIntOrNull("local_only"),
                inTopGroup = cursor.getIntOrNull("top_group"),
                visible = cursor.getIntOrNull("visible"),
                syncEnabled = cursor.getIntOrNull("sync_enabled"),
                notificationsEnabled = cursor.getIntOrNull("notifications_enabled"),
                pushEnabled = cursor.getIntOrNull("push_enabled"),
                lastUpdated = cursor.getLongOrNull("last_updated"),
                unreadCount = cursor.getIntOrNull("unread_count"),
                visibleLimit = cursor.getIntOrNull("visible_limit"),
                status = cursor.getStringOrNull("status"),
                flaggedCount = cursor.getIntOrNull("flagged_count"),
                moreMessages = cursor.getStringOrNull("more_messages"),
                accountId = cursor.getStringOrNull("account_id"),
            )
        }
    }
}

data class FolderEntry(
    val id: Long?,
    val name: String?,
    val type: String?,
    val serverId: String?,
    val isLocalOnly: Int?,
    val inTopGroup: Int?,
    val visible: Int?,
    val syncEnabled: Int?,
    val notificationsEnabled: Int?,
    val pushEnabled: Int?,
    val lastUpdated: Long?,
    val unreadCount: Int?,
    val visibleLimit: Int?,
    val status: String?,
    val flaggedCount: Int?,
    val moreMessages: String?,
    val accountId: String? = null,
)

class FlagMessageOperationsTest : RobolectricTest() {
    private lateinit var sqliteDatabase: SQLiteDatabase
    private lateinit var flagMessageOperations: FlagMessageOperations

    @Before
    fun setUp() {
        sqliteDatabase = createDatabase()
        val lockableDatabase = createLockableDatabaseMock(sqliteDatabase)
        flagMessageOperations = FlagMessageOperations(lockableDatabase)
    }

    @After
    fun tearDown() {
        sqliteDatabase.close()
    }

    @Test
    fun `refresh changes only matched live rows without replacing internal flags`() {
        val folder = sqliteDatabase.createFolder(serverId = "box")
        sqliteDatabase.createFolderExtraValue(folder, name = "imapUidValidity", number = 8L)
        val live = sqliteDatabase.createMessage(folder, uid = "2", flags = "X_DOWNLOADED_FULL")
        sqliteDatabase.createMessage(folder, uid = "3", deleted = true)
        val page = app.smallthings.email.legacy.backend.api.PollFlags(
            "box", 8L, arrayOf("1", "2", "3"), byteArrayOf(3, 3, 3), 3, true,
        )

        assertThat(flagMessageOperations.applyPollFlags(folder, page)).isTrue()
        assertThat(page.changed.toList()).isEqualTo(listOf(false, true, false))
        val message = sqliteDatabase.readMessages().first { it.id == live }
        assertThat(message.read).isEqualTo(1)
        assertThat(message.flagged).isEqualTo(1)
        assertThat(message.flags).isEqualTo("X_DOWNLOADED_FULL")
        assertThat(flagMessageOperations.applyPollFlags(folder, page)).isFalse()
        assertThat(page.changed.any { it }).isFalse()
    }

    @Test
    fun `reject legacy projection before interpreting a message id as a valid snapshot`() {
        val page = app.smallthings.email.legacy.backend.api.PollFlags(
            "box", 8L, arrayOf("1"), byteArrayOf(1), 1, false,
        )
        val rows = LongArray(1)
        // 16384 also encodes generation 8 with all flags clear.
        sqliteDatabase.rawQuery("SELECT 0,8,16384,0,0,0,0,0", emptyArray<String>()).use { cursor ->
            val error = runCatching { flagMessageOperations.readFlagSnapshots(cursor, page, rows) }.exceptionOrNull()
            assertThat(error is app.smallthings.email.core.common.exception.MessagingException).isTrue()
            assertThat(cursor.position).isEqualTo(-1)
            assertThat(rows[0]).isEqualTo(0L)
        }
    }

    @Test
    fun `a local snapshot cannot supply provider flags`() {
        val page = app.smallthings.email.legacy.backend.api.PollFlags(
            "box", 8L, arrayOf("1"), byteArrayOf(1), 1, false,
        )
        val rows = LongArray(1)
        for (bits in 1L..31L) {
            val error = runCatching { page.observe(rows, 0, (8L shl 11) or bits) }.exceptionOrNull()
            assertThat(error is app.smallthings.email.core.common.exception.MessagingException).isTrue()
            assertThat(rows[0]).isEqualTo(0L)
        }
        page.observe(rows, 0, 8L shl 11)
        assertThat(rows[0]).isEqualTo((8L shl 11) or 1L)
    }

    @Test
    fun `a failed second write rolls back without handing out a partial change receipt`() {
        val folder = sqliteDatabase.createFolder(serverId = "box")
        sqliteDatabase.createFolderExtraValue(folder, name = "imapUidValidity", number = 8L)
        val first = sqliteDatabase.createMessage(folder, uid = "1")
        sqliteDatabase.createMessage(folder, uid = "2")
        val page = app.smallthings.email.legacy.backend.api.PollFlags(
            "box", 8L, arrayOf("1", "2"), byteArrayOf(1, 1), 1, false,
        )
        sqliteDatabase.execSQL("CREATE TRIGGER fail_flag BEFORE UPDATE ON messages WHEN OLD.uid='2' " +
            "BEGIN SELECT RAISE(ABORT, 'flag fixture'); END")
        val failure = runCatching { flagMessageOperations.applyPollFlags(folder, page) }.exceptionOrNull()
        assertThat(failure is android.database.sqlite.SQLiteException).isTrue()
        assertThat(page.changed.any { it }).isFalse()
        assertThat(sqliteDatabase.readMessages().first { it.id == first }.read).isEqualTo(0)
        sqliteDatabase.execSQL("DROP TRIGGER fail_flag")
        assertThat(flagMessageOperations.applyPollFlags(folder, page)).isTrue()
        assertThat(page.changed.toList()).isEqualTo(listOf(true, true))
    }

    @Test(expected = app.smallthings.email.core.common.exception.MessagingException::class)
    fun `refresh refuses a changed UIDVALIDITY before a write`() {
        val folder = sqliteDatabase.createFolder(serverId = "box")
        sqliteDatabase.createFolderExtraValue(folder, name = "imapUidValidity", number = 9L)
        sqliteDatabase.createMessage(folder, uid = "1")
        val page = app.smallthings.email.legacy.backend.api.PollFlags(
            "box", 8L, arrayOf("1"), byteArrayOf(1), 1, false,
        )
        flagMessageOperations.applyPollFlags(folder, page)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `empty messageIds list`() {
        flagMessageOperations.setFlag(emptyList(), Flag.SEEN, true)
    }

    @Test
    fun `mark one message as answered`() {
        val messageId = sqliteDatabase.createMessage(folderId = 1, uid = "uid1", answered = false)
        sqliteDatabase.createMessage(folderId = 1, uid = "uid2", answered = false)
        val messageIds = listOf(messageId)

        flagMessageOperations.setFlag(messageIds, Flag.ANSWERED, true)

        val messages = sqliteDatabase.readMessages()

        val message = messages.find { it.id == messageId } ?: error("Original message not found")
        assertThat(message.answered).isEqualTo(1)

        val otherMessages = messages.filterNot { it.id == messageId }
        assertThat(otherMessages).hasSize(1)
        assertThat(otherMessages.all { it.answered == 0 }).isTrue()
    }

    @Test
    fun `mark multiple messages as read`() {
        val messageId1 = sqliteDatabase.createMessage(folderId = 1, uid = "uid1", read = false)
        val messageId2 = sqliteDatabase.createMessage(folderId = 1, uid = "uid2", read = false)
        val messageId3 = sqliteDatabase.createMessage(folderId = 1, uid = "uid3", read = false)
        sqliteDatabase.createMessage(folderId = 1, uid = "uidx", read = false)
        val messageIds = listOf(messageId1, messageId2, messageId3)

        flagMessageOperations.setFlag(messageIds, Flag.SEEN, true)

        val messages = sqliteDatabase.readMessages()

        val affectedMessages = messages.filter { it.id in messageIds }
        assertThat(affectedMessages).hasSize(3)
        assertThat(affectedMessages.all { it.read == 1 }).isTrue()

        val otherMessages = messages.filterNot { it.id in messageIds }
        assertThat(otherMessages).hasSize(1)
        assertThat(otherMessages.all { it.read == 0 }).isTrue()
    }

    @Test
    fun `mark message as read`() {
        sqliteDatabase.createMessage(folderId = 1, uid = "uid1", read = false)

        flagMessageOperations.setMessageFlag(folderId = 1, messageServerId = "uid1", Flag.SEEN, true)

        val message = sqliteDatabase.readMessages().first()
        assertThat(message.read).isEqualTo(1)
    }

    @Test
    fun `mark message as unread`() {
        sqliteDatabase.createMessage(folderId = 1, uid = "uid1", read = true)

        flagMessageOperations.setMessageFlag(folderId = 1, messageServerId = "uid1", Flag.SEEN, false)

        val message = sqliteDatabase.readMessages().first()
        assertThat(message.read).isEqualTo(0)
    }

    @Test
    fun `mark message as X_DOWNLOADED_FULL`() {
        sqliteDatabase.createMessage(folderId = 1, uid = "uid1", flags = "X_SUBJECT_DECRYPTED")

        flagMessageOperations.setMessageFlag(folderId = 1, messageServerId = "uid1", Flag.X_DOWNLOADED_FULL, true)

        val message = sqliteDatabase.readMessages().first()
        val readFlags = message.flags!!.split(',').toSet()
        assertThat(readFlags).isEqualTo(setOf("X_SUBJECT_DECRYPTED", "X_DOWNLOADED_FULL"))
    }

    @Test
    fun `remove X_DOWNLOADED_FULL flag`() {
        sqliteDatabase.createMessage(folderId = 1, uid = "uid1", flags = "X_DOWNLOADED_FULL")

        flagMessageOperations.setMessageFlag(folderId = 1, messageServerId = "uid1", Flag.X_DOWNLOADED_FULL, false)

        val message = sqliteDatabase.readMessages().first()
        assertThat(message.flags).isEqualTo("")
    }
}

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
