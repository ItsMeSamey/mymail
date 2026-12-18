package app.smallthings.email.legacy.storage.messages

import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.compat.legacy.mailstore.MessageMapper
import app.smallthings.email.compat.legacy.message.extractors.PreviewResult.PreviewType
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.search.sql.LocalQuery
import app.smallthings.email.feature.search.sql.MessageRowsQuery
import app.smallthings.email.feature.search.sql.SqlWhereClause
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.storage.RobolectricTest
import app.smallthings.email.legacy.logging.Log
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.After
import org.junit.Before
import org.junit.Test

class RetrieveMessageListOperationsTest : RobolectricTest() {
    private val accountId = AccountIdFactory.create()
    private lateinit var sqliteDatabase: SQLiteDatabase
    private lateinit var retrieveMessageListOperations: RetrieveMessageListOperations

    @Before
    fun setUp() {
        Log.logger = TestLogger()
        sqliteDatabase = createDatabase()
        val lockableDatabase = createLockableDatabaseMock(sqliteDatabase)
        retrieveMessageListOperations = RetrieveMessageListOperations(lockableDatabase)
    }

    @After
    fun tearDown() {
        sqliteDatabase.close()
    }

    @Test
    fun `a missing or unrecognized snippet never drops the message row`() {
        val folder = sqliteDatabase.createFolder()
        val id = sqliteDatabase.createMessage(folder, uid = "synthetic", preview = "stale text")
        sqliteDatabase.createThread(id, root = 31L)
        for ((stored, text, expected) in listOf<Triple<Any?, Any?, PreviewType>>(
            Triple(null, "stale text", PreviewType.ERROR),
            Triple(byteArrayOf(116, 101, 120, 116), "stale text", PreviewType.ERROR),
            Triple("text", byteArrayOf(65), PreviewType.ERROR),
            Triple("future", "stale text", PreviewType.ERROR),
            Triple("error", "stale text", PreviewType.ERROR),
            Triple("text\u0000suffix", "stale text", PreviewType.ERROR),
            Triple("encrypted\u0000", "stale text", PreviewType.ERROR),
            Triple(1, "stale text", PreviewType.ERROR),
            Triple("encrypted", ByteArray(65536), PreviewType.ENCRYPTED),
            Triple("TEXT", "stale text", PreviewType.ERROR),
            Triple("encrypted", "stale text", PreviewType.ENCRYPTED),
            Triple("none", "stale text", PreviewType.NONE),
            Triple("text", null, PreviewType.ERROR),
            Triple("text", "", PreviewType.TEXT),
            Triple("text", "1", PreviewType.TEXT),
            Triple("text", "a\u0000b", PreviewType.TEXT),
            Triple("text", "📬".repeat(520), PreviewType.TEXT),
        )) {
            sqliteDatabase.execSQL("UPDATE messages SET preview_type=?,preview=? WHERE id=?", arrayOf(stored, text, id))
            val original = if (expected == PreviewType.TEXT) {
                sqliteDatabase.rawQuery("SELECT preview FROM messages WHERE id=?", arrayOf(id.toString())).use {
                    check(it.moveToFirst())
                    it.getString(0)
                }
            } else null
            for (grouped in listOf(false, true)) {
                val query = fixtureQuery(grouped, "folder_id = ?", arrayOf(folder.toString()))
                val (key, result) = retrieveMessageListOperations.getMessageRows(query) { it.id to it.preview }.single()
                assertThat(key).isEqualTo(id)
                assertThat(result.previewType).isEqualTo(expected)
                assertThat(result.isPreviewTextAvailable).isEqualTo(expected == PreviewType.TEXT)
                if (expected == PreviewType.TEXT) assertThat(result.previewText).isEqualTo(checkNotNull(original))
            }
        }
    }

    @Test
    fun `a corrupt text tag cannot expose stale content through cursor decoding`() {
        val folder = sqliteDatabase.createFolder()
        val id = sqliteDatabase.createMessage(folder, uid = "synthetic", preview = "stale")
        sqliteDatabase.createThread(id)
        // Overlong 't' followed by 'ext'. Verify the bytes without decoding the invalid tag.
        sqliteDatabase.execSQL("UPDATE messages SET preview_type=CAST(x'C1B4657874' AS TEXT) WHERE id=?", arrayOf(id))
        sqliteDatabase.rawQuery("SELECT typeof(preview_type),hex(preview_type) FROM messages", null).use {
            check(it.moveToFirst())
            assertThat(it.getString(0)).isEqualTo("text")
            assertThat(it.getString(1)).isEqualTo("C1B4657874")
        }
        val result = getMessagesFromFolder(folder) { it.preview }.single()
        assertThat(result.previewType).isEqualTo(PreviewType.ERROR)
        assertThat(result.isPreviewTextAvailable).isFalse()
    }

    @Test
    fun `typed envelopes retain header generation and revision or notification suffixes`() {
        val folder = sqliteDatabase.createFolder()
        val part = sqliteDatabase.createMessagePart(header = "synthetic")
        val id = sqliteDatabase.createMessage(
            folder, uid = "mail", messagePartId = part, previewType = PreviewType.ENCRYPTED, preview = "stale",
        )
        sqliteDatabase.createThread(id, root = 31L)
        sqliteDatabase.execSQL("INSERT INTO folder_extra_values(folder_id,name,value_integer) VALUES(?,'imapUidValidity',71)", arrayOf(folder))
        sqliteDatabase.execSQL("INSERT INTO notifications(message_id,notification_id,timestamp) VALUES(?,82,93)", arrayOf(id))

        fun checkProjection(kind: Int, source: String, args: Array<String>, vararg suffix: String) {
            sqliteDatabase.rawQuery(LocalQuery.statement(kind, source), args).use { row ->
                assertThat(row.moveToFirst()).isTrue()
                assertThat(row.columnCount).isEqualTo(26 + suffix.size)
                assertThat(row.getLong(5)).isEqualTo(id)
                assertThat(row.getColumnName(14)).isEqualTo("stored_preview")
                assertThat(LocalQuery.previewType(row, 14)).isEqualTo(PreviewType.ENCRYPTED)
                assertThat(row.getLong(16)).isEqualTo(31L)
                assertThat(row.getLong(22)).isEqualTo(part)
                assertThat(row.getBlob(24).decodeToString()).isEqualTo("synthetic")
                assertThat(row.getLong(25)).isEqualTo(71L)
                suffix.forEachIndexed { i, name -> assertThat(row.getColumnName(26 + i)).isEqualTo(name) }
                if (kind == LocalQuery.NOTIFICATIONS) {
                    assertThat(row.getInt(26)).isEqualTo(82)
                    assertThat(row.getLong(27)).isEqualTo(93L)
                }
                assertThat(row.moveToNext()).isFalse()
            }
        }
        val scope = arrayOf("mail", folder.toString())
        checkProjection(LocalQuery.UID_ROWS, "1", scope)
        checkProjection(LocalQuery.THREAD_ROWS, "1", arrayOf("31"))
        checkProjection(LocalQuery.NOTIFICATIONS, "0", arrayOf("owner"), "notification_id", "timestamp")
        checkProjection(45, "ENVELOPE", scope, "subject_revision")
        checkProjection(45, "SAMPLE", arrayOf("owner", "owner") + scope, "reader_body_revision", "subject_revision")
        val neighbor = scope + arrayOf(id.toString(), "owner", "owner")
        checkProjection(45, "NEIGHBOR", neighbor)
        // Even a hidden payload must still count against the raw advisory read bound.
        sqliteDatabase.execSQL("UPDATE messages SET preview=zeroblob(8193) WHERE id=?", arrayOf(id))
        sqliteDatabase.rawQuery(LocalQuery.statement(45, "NEIGHBOR"), neighbor).use { assertThat(it.moveToFirst()).isFalse() }
        checkProjection(45, "ENVELOPE", scope, "subject_revision")
    }

    @Test
    fun `thread rows report the representative message's stored outbox role`() {
        val regular = sqliteDatabase.createFolder(type = "unknown")
        val outbox = sqliteDatabase.createFolder(type = "outbox")
        val first = sqliteDatabase.createMessage(regular, uid = "a", date = 1L)
        val root = sqliteDatabase.createThread(first)
        val last = sqliteDatabase.createMessage(outbox, uid = "b", date = 2L)
        sqliteDatabase.createThread(last, root = root)

        val role = MessageMapper { message -> message.folderId to message.isInOutbox }
        val all = SqlWhereClause.Builder()
        assertThat(retrieveMessageListOperations.getMessageRows(all.messageRows(accountId, false, "date ASC"), role))
            .containsExactly(regular to false, outbox to true)
        assertThat(retrieveMessageListOperations.getMessageRows(MessageRowsQuery.forThread(accountId, root, "date ASC"), role))
            .containsExactly(regular to false, outbox to true)
        assertThat(retrieveMessageListOperations.getMessageRows(all.messageRows(accountId, true, "date ASC"), role))
            .containsExactly(outbox to true)
    }

    @Test
    fun `visible quota skips hidden rows and does not visit the cursor suffix`() {
        val folder = sqliteDatabase.createFolder()
        val ids = (1L..5L).map { date ->
            sqliteDatabase.createMessage(folder, uid = date.toString(), date = date).also {
                sqliteDatabase.createThread(it)
            }
        }
        val query = SqlWhereClause.Builder().messageRows(accountId, false, "date ASC")
        val visited = mutableListOf<Long>()
        val rows = retrieveMessageListOperations.getMessageRows(query.limitVisibleRows(2)) { message ->
            message.id.also(visited::add).takeUnless { it == ids[1] }
        }
        assertThat(rows).containsExactly(ids[0], ids[2])
        assertThat(visited).containsExactly(ids[0], ids[1], ids[2])
        assertThat(retrieveMessageListOperations.getMessageRows(query) { it.id })
            .containsExactly(ids[0], ids[1], ids[2], ids[3], ids[4])
    }

    @Test
    fun `getMessages() on empty folder`() {
        val folderId = sqliteDatabase.createFolder()

        val result = getMessagesFromFolder(folderId) { "unexpected" }

        assertThat(result).isEmpty()
    }

    @Test
    fun `getMessages() with only a deleted message`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId = sqliteDatabase.createMessage(folderId, uid = "uid1", deleted = true)
        sqliteDatabase.createThread(messageId)

        val result = getMessagesFromFolder(folderId) { "unexpected" }

        assertThat(result).isEmpty()
    }

    @Test
    fun `getMessages() with single message`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId = sqliteDatabase.createMessage(
            folderId,
            uid = "uid1",
            subject = "subject",
            date = 123L,
            senderList = Address.pack(Address.parse("from@domain.example")),
            toList = Address.pack(Address.parse("to@domain.example")),
            ccList = Address.pack(Address.parse("cc1@domain.example, cc2@domain.example")),
            attachmentCount = 1,
            internalDate = 456L,
            previewType = PreviewType.TEXT,
            preview = "preview",
            read = true,
            flagged = true,
            answered = true,
            forwarded = true,
        )
        val threadId = sqliteDatabase.createThread(messageId)

        val result = getMessagesFromFolder(folderId) { message ->
            assertThat(message.id).isEqualTo(messageId)
            assertThat(message.messageServerId).isEqualTo("uid1")
            assertThat(message.folderId).isEqualTo(folderId)
            assertThat(message.fromAddresses).containsExactly(Address("from@domain.example"))
            assertThat(message.toAddresses).containsExactly(Address("to@domain.example"))
            assertThat(message.ccAddresses).containsExactly(
                Address("cc1@domain.example"),
                Address("cc2@domain.example"),
            )
            assertThat(message.messageDate).isEqualTo(123L)
            assertThat(message.internalDate).isEqualTo(456L)
            assertThat(message.subject).isEqualTo("subject")
            assertThat(message.preview.previewType).isEqualTo(PreviewType.TEXT)
            assertThat(message.preview.previewText).isEqualTo("preview")
            assertThat(message.isRead).isTrue()
            assertThat(message.isStarred).isTrue()
            assertThat(message.isAnswered).isTrue()
            assertThat(message.isForwarded).isTrue()
            assertThat(message.hasAttachments).isTrue()
            assertThat(message.threadRoot).isEqualTo(threadId)
            assertThat(message.threadCount).isEqualTo(0)
            "OK"
        }

        assertThat(result).containsExactly("OK")
    }

    @Test
    fun `getMessages() with folder containing an empty message`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(folderId, empty = true)
        val threadId1 = sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(folderId, uid = "uid2")
        sqliteDatabase.createThread(messageId2, root = threadId1)

        val result = getThreadedMessagesFromFolder(folderId) { message -> message.id }

        assertThat(result).containsExactly(messageId2)
    }

    @Test
    fun `getMessages() with folder containing a deleted message`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(folderId, deleted = true)
        sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(folderId, uid = "uid2")
        sqliteDatabase.createThread(messageId2)

        val result = getThreadedMessagesFromFolder(folderId) { message -> message.id }

        assertThat(result).containsExactly(messageId2)
    }

    @Test
    fun `getMessages() selecting only unread messages`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(folderId, uid = "uid1", read = false)
        sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(folderId, uid = "uid2", read = true)
        sqliteDatabase.createThread(messageId2)
        val messageId3 = sqliteDatabase.createMessage(folderId, uid = "uid3", read = false)
        sqliteDatabase.createThread(messageId3)

        val result = retrieveMessageListOperations.getMessageRows(
            fixtureQuery(true, "folder_id = ? AND read = 0", arrayOf(folderId.toString())),
        ) { message ->
            message.id
        }

        assertThat(result).containsExactly(messageId3, messageId1)
    }

    @Test
    fun `getThreadedMessages() on empty folder`() {
        val folderId = sqliteDatabase.createFolder()

        val result = getThreadedMessagesFromFolder(folderId) { "unexpected" }

        assertThat(result).isEmpty()
    }

    @Test
    fun `getThreadedMessages() with only a deleted message`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId = sqliteDatabase.createMessage(folderId, uid = "uid1", deleted = true)
        sqliteDatabase.createThread(messageId)

        val result = getThreadedMessagesFromFolder(folderId) { "unexpected" }

        assertThat(result).isEmpty()
    }

    @Test
    fun `getThreadedMessages() with single message`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId = sqliteDatabase.createMessage(
            folderId,
            uid = "uid1",
            subject = "subject",
            date = 123L,
            senderList = Address.pack(Address.parse("from@domain.example")),
            toList = Address.pack(Address.parse("to@domain.example")),
            ccList = Address.pack(Address.parse("cc1@domain.example, cc2@domain.example")),
            attachmentCount = 1,
            internalDate = 456L,
            previewType = PreviewType.TEXT,
            preview = "preview",
            read = true,
            flagged = true,
            answered = true,
            forwarded = true,
        )
        val threadId = sqliteDatabase.createThread(messageId)

        val result = getThreadedMessagesFromFolder(folderId) { message ->
            assertThat(message.id).isEqualTo(messageId)
            assertThat(message.messageServerId).isEqualTo("uid1")
            assertThat(message.folderId).isEqualTo(folderId)
            assertThat(message.fromAddresses).containsExactly(Address("from@domain.example"))
            assertThat(message.toAddresses).containsExactly(Address("to@domain.example"))
            assertThat(message.ccAddresses).containsExactly(
                Address("cc1@domain.example"),
                Address("cc2@domain.example"),
            )
            assertThat(message.messageDate).isEqualTo(123L)
            assertThat(message.internalDate).isEqualTo(456L)
            assertThat(message.subject).isEqualTo("subject")
            assertThat(message.preview.previewType).isEqualTo(PreviewType.TEXT)
            assertThat(message.preview.previewText).isEqualTo("preview")
            assertThat(message.isRead).isTrue()
            assertThat(message.isStarred).isTrue()
            assertThat(message.isAnswered).isTrue()
            assertThat(message.isForwarded).isTrue()
            assertThat(message.hasAttachments).isTrue()
            assertThat(message.threadRoot).isEqualTo(threadId)
            assertThat(message.threadCount).isEqualTo(1)
            "OK"
        }

        assertThat(result).containsExactly("OK")
    }

    @Test
    fun `getThreadedMessages() with thread containing an empty message`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(folderId, empty = true)
        val threadId1 = sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(folderId, uid = "uid2")
        sqliteDatabase.createThread(messageId2, root = threadId1)

        val result = getThreadedMessagesFromFolder(folderId) { message ->
            assertThat(message.id).isEqualTo(messageId2)
            assertThat(message.messageServerId).isEqualTo("uid2")
            assertThat(message.threadRoot).isEqualTo(threadId1)
            "OK"
        }

        assertThat(result).containsExactly("OK")
    }

    @Test
    fun `getThreadedMessages() should return latest message in thread`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(
            folderId,
            uid = "uid1",
            date = 1000L,
            internalDate = 1001L,
        )
        val threadId1 = sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(
            folderId,
            uid = "uid2",
            date = 2000L,
            internalDate = 2001L,
        )
        sqliteDatabase.createThread(messageId2, root = threadId1)

        val result = getThreadedMessagesFromFolder(folderId) { message ->
            assertThat(message.id).isEqualTo(messageId2)
            assertThat(message.messageDate).isEqualTo(2000L)
            assertThat(message.internalDate).isEqualTo(2001L)
            "OK"
        }

        assertThat(result).containsExactly("OK")
    }

    @Test
    fun `tied date cannot select an unstarred representative for a starred query`() {
        val folder = sqliteDatabase.createFolder()
        val unstarred = sqliteDatabase.createMessage(folder, uid = "unstarred", date = 2L, flagged = false)
        val root = sqliteDatabase.createThread(unstarred)
        val starred = sqliteDatabase.createMessage(folder, uid = "starred", date = 2L, flagged = true)
        sqliteDatabase.createThread(starred, root = root)

        val result = retrieveMessageListOperations.getMessageRows(
            fixtureQuery(true, "messages.flagged = ?", arrayOf("1")),
        ) { row ->
            assertThat(row.isStarred).isTrue()
            assertThat(row.threadCount).isEqualTo(1)
            row.id
        }

        assertThat(result).containsExactly(starred)
    }

    @Test
    fun `thread search chooses the highest matching ID at the latest date and keeps date ordering`() {
        val folder = sqliteDatabase.createFolder()
        val first = sqliteDatabase.createMessage(folder, uid = "first", subject = "match first", date = 3L)
        val root = sqliteDatabase.createThread(first)
        val last = sqliteDatabase.createMessage(folder, uid = "last", subject = "match last", date = 3L)
        sqliteDatabase.createThread(last, root = root)
        val excluded = sqliteDatabase.createMessage(folder, uid = "other", subject = "other", date = 3L)
        sqliteDatabase.createThread(excluded, root = root)
        val older = sqliteDatabase.createMessage(folder, uid = "older", subject = "match older", date = 2L)
        sqliteDatabase.createThread(older, root = root)
        val newerThread = sqliteDatabase.createMessage(folder, uid = "new", subject = "match new", date = 4L)
        sqliteDatabase.createThread(newerThread)

        val result = retrieveMessageListOperations.getMessageRows(
            fixtureQuery(true, "messages.subject LIKE ?", arrayOf("match%")),
        ) { row -> row.id to row.threadCount }

        assertThat(result).containsExactly(newerThread to 1, last to 3)
    }

    @Test
    fun `getThreadedMessages() should return 'unread' when at least one message in thread is marked as unread`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(folderId, uid = "uid1", read = true)
        val threadId1 = sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(folderId, uid = "uid2", read = false)
        sqliteDatabase.createThread(messageId2, root = threadId1)

        val result = getThreadedMessagesFromFolder(folderId) { message ->
            assertThat(message.isRead).isFalse()
            "OK"
        }

        assertThat(result).containsExactly("OK")
    }

    @Test
    fun `getThreadedMessages() should return 'read' when all messages in thread are marked as read`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(folderId, uid = "uid1", read = true)
        val threadId1 = sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(folderId, uid = "uid2", read = true)
        sqliteDatabase.createThread(messageId2, root = threadId1)

        val result = getThreadedMessagesFromFolder(folderId) { message ->
            assertThat(message.isRead).isTrue()
            "OK"
        }

        assertThat(result).containsExactly("OK")
    }

    @Test
    fun `getThreadedMessages() should return 'starred' when at least one message in thread is marked as starred`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(folderId, uid = "uid1", flagged = false)
        val threadId1 = sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(folderId, uid = "uid2", flagged = true)
        sqliteDatabase.createThread(messageId2, root = threadId1)

        val result = getThreadedMessagesFromFolder(folderId) { message ->
            assertThat(message.isStarred).isTrue()
            "OK"
        }

        assertThat(result).containsExactly("OK")
    }

    @Test
    fun `getThreadedMessages() should return 'not starred' when all messages in thread are not marked as starred`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(folderId, uid = "uid1", flagged = false)
        val threadId1 = sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(folderId, uid = "uid2", flagged = false)
        sqliteDatabase.createThread(messageId2, root = threadId1)

        val result = getThreadedMessagesFromFolder(folderId) { message ->
            assertThat(message.isStarred).isFalse()
            "OK"
        }

        assertThat(result).containsExactly("OK")
    }

    @Test
    fun `getThreadedMessages() should return 'not answered' when not all messages in thread are marked as answered`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(folderId, uid = "uid1", answered = false)
        val threadId1 = sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(folderId, uid = "uid2", answered = true)
        sqliteDatabase.createThread(messageId2, root = threadId1)

        val result = getThreadedMessagesFromFolder(folderId) { message ->
            assertThat(message.isAnswered).isFalse()
            "OK"
        }

        assertThat(result).containsExactly("OK")
    }

    @Test
    fun `getThreadedMessages() should return 'answered' when all messages in thread are marked as answered`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(folderId, uid = "uid1", answered = true)
        val threadId1 = sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(folderId, uid = "uid2", answered = true)
        sqliteDatabase.createThread(messageId2, root = threadId1)

        val result = getThreadedMessagesFromFolder(folderId) { message ->
            assertThat(message.isAnswered).isTrue()
            "OK"
        }

        assertThat(result).containsExactly("OK")
    }

    @Test
    fun `getThreadedMessages() should return 'not forwarded' when not all messages in thread are marked as forwarded`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(folderId, uid = "uid1", forwarded = true)
        val threadId1 = sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(folderId, uid = "uid2", forwarded = false)
        sqliteDatabase.createThread(messageId2, root = threadId1)

        val result = getThreadedMessagesFromFolder(folderId) { message ->
            assertThat(message.isForwarded).isFalse()
            "OK"
        }

        assertThat(result).containsExactly("OK")
    }

    @Test
    fun `getThreadedMessages() should return 'forwarded' when all messages in thread are marked as forwarded`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(folderId, uid = "uid1", forwarded = true)
        val threadId1 = sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(folderId, uid = "uid2", forwarded = true)
        sqliteDatabase.createThread(messageId2, root = threadId1)

        val result = getThreadedMessagesFromFolder(folderId) { message ->
            assertThat(message.isForwarded).isTrue()
            "OK"
        }

        assertThat(result).containsExactly("OK")
    }

    @Test
    fun `getThreadedMessages() should return 'has attachment' when at least one message in thread contains an attachment`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(folderId, uid = "uid1", attachmentCount = 1)
        val threadId1 = sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(folderId, uid = "uid2", attachmentCount = 0)
        sqliteDatabase.createThread(messageId2, root = threadId1)

        val result = getThreadedMessagesFromFolder(folderId) { message ->
            assertThat(message.hasAttachments).isTrue()
            "OK"
        }

        assertThat(result).containsExactly("OK")
    }

    @Test
    fun `getThreadedMessages() should return 'has no attachment' when no message in thread contains an attachment`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(folderId, uid = "uid1", attachmentCount = 0)
        val threadId1 = sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(folderId, uid = "uid2", attachmentCount = 0)
        sqliteDatabase.createThread(messageId2, root = threadId1)

        val result = getThreadedMessagesFromFolder(folderId) { message ->
            assertThat(message.hasAttachments).isFalse()
            "OK"
        }

        assertThat(result).containsExactly("OK")
    }

    @Test
    fun `getThreadedMessages() with 3 messages in thread`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(folderId, uid = "uid1")
        val threadId1 = sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(folderId, uid = "uid2")
        sqliteDatabase.createThread(messageId2, root = threadId1)
        val messageId3 = sqliteDatabase.createMessage(folderId, uid = "uid3")
        sqliteDatabase.createThread(messageId3, root = threadId1)

        val result = getThreadedMessagesFromFolder(folderId) { message ->
            assertThat(message.threadCount).isEqualTo(3)
            "OK"
        }

        assertThat(result).containsExactly("OK")
    }

    @Test
    fun `getThreadedMessages() should not include empty messages in thread count`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(folderId, uid = "uid1", empty = true)
        val threadId1 = sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(folderId, uid = "uid2")
        sqliteDatabase.createThread(messageId2, root = threadId1)
        val messageId3 = sqliteDatabase.createMessage(folderId, uid = "uid3")
        sqliteDatabase.createThread(messageId3, root = threadId1)

        val result = getThreadedMessagesFromFolder(folderId) { message ->
            assertThat(message.threadCount).isEqualTo(2)
            "OK"
        }

        assertThat(result).containsExactly("OK")
    }

    @Test
    fun `getThread() with empty message as thread root`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(folderId, empty = true)
        val threadId1 = sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(folderId, uid = "uid2")
        sqliteDatabase.createThread(messageId2, root = threadId1)
        val messageId3 = sqliteDatabase.createMessage(folderId, uid = "uid3")
        sqliteDatabase.createThread(messageId3, root = threadId1)

        val result = retrieveMessageListOperations.getMessageRows(
            MessageRowsQuery.forThread(accountId, threadId1, "date DESC"),
        ) { it.id }

        assertThat(result).containsExactly(messageId2, messageId3)
    }

    @Test
    fun `getThread() should only return messages in thread`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(folderId, uid = "uid1")
        sqliteDatabase.createThread(messageId1)
        val messageId2 = sqliteDatabase.createMessage(folderId, uid = "uid2")
        val threadId2 = sqliteDatabase.createThread(messageId2)
        val messageId3 = sqliteDatabase.createMessage(folderId, uid = "uid3")
        sqliteDatabase.createThread(messageId3, root = threadId2)

        val result = retrieveMessageListOperations.getMessageRows(
            MessageRowsQuery.forThread(accountId, threadId2, "date DESC"),
        ) { it.id }

        assertThat(result).containsExactly(messageId2, messageId3)
    }

    private fun <T> getMessagesFromFolder(folderId: Long, mapper: MessageMapper<T?>): List<T> =
        retrieveMessageListOperations.getMessageRows(fixtureQuery(false, "folder_id = ?", arrayOf(folderId.toString())), mapper)

    private fun <T> getThreadedMessagesFromFolder(folderId: Long, mapper: MessageMapper<T?>): List<T> =
        retrieveMessageListOperations.getMessageRows(fixtureQuery(true, "folder_id = ?", arrayOf(folderId.toString())), mapper)

    private fun fixtureQuery(grouped: Boolean, where: String, args: Array<String>): MessageRowsQuery =
        MessageRowsQuery.fromPredicate(accountId, grouped, "date DESC, id DESC", where, args)
}
