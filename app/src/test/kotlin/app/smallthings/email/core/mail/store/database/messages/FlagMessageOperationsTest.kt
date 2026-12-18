package app.smallthings.email.legacy.storage.messages

import android.database.sqlite.SQLiteDatabase
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import app.smallthings.email.legacy.storage.RobolectricTest
import app.smallthings.email.core.common.mail.Flag
import org.junit.After
import org.junit.Before
import org.junit.Test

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
