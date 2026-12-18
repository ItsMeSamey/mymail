package app.smallthings.email.legacy.storage.messages

import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.backend.ThreadHeaderBackend
import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.extracting
import assertk.assertions.hasSize
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import app.smallthings.email.legacy.storage.RobolectricTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock

class DeleteMessageOperationsTest : RobolectricTest() {
    private val messagePartDirectory = createRandomTempDirectory()
    private lateinit var fixture: AttachmentDatabaseFixture
    private lateinit var sqliteDatabase: SQLiteDatabase
    private lateinit var deleteMessageOperations: DeleteMessageOperations

    @Before
    fun setUp() {
        fixture = AttachmentDatabaseFixture(messagePartDirectory)
        sqliteDatabase = fixture.sqlite
        val lockableDatabase = fixture.database
        val attachmentFileManager = AttachmentFileManager(fixture.files, mock())
        deleteMessageOperations = DeleteMessageOperations(lockableDatabase, attachmentFileManager)
    }

    @After
    fun tearDown() {
        fixture.close()
    }

    @Test
    fun `stale local UID or body never authorizes retiring a new row`() {
        val folder = sqliteDatabase.createFolder()
        val root = sqliteDatabase.createMessagePart(dataLocation = 2, directory = messagePartDirectory)
        val id = sqliteDatabase.createMessage(folderId = folder, uid = "new", messagePartId = root)
        fixture.database.execute<Unit>(true) { db ->
            check(!ThreadHeaderBackend.removeLocal(db, folder, id, root, "old", false) { error("retired stale UID") })
            check(!ThreadHeaderBackend.removeLocal(db, folder, id, root + 1, "new", false) { error("retired stale part") })
            check(!ThreadHeaderBackend.removeLocal(db, folder, id, root, "new", true) { error("retired undeleted row") })
        }
        assertThat(sqliteDatabase.readMessages()).hasSize(1)
        assertThat(sqliteDatabase.readMessageParts()).hasSize(1)
    }

    @Test
    fun `rejected delete leaves disk data and SQL in the outer rollback image`() {
        val folder = sqliteDatabase.createFolder()
        val root = sqliteDatabase.createMessagePart(dataLocation = 2, directory = messagePartDirectory)
        val id = sqliteDatabase.createMessage(folderId = folder, uid = "remove", messagePartId = root)
        sqliteDatabase.createThread(id)
        val file = messagePartDirectory.resolve(root.toString()).apply { writeText("keep") }
        sqliteDatabase.execSQL("CREATE TRIGGER reject_delete BEFORE DELETE ON messages BEGIN SELECT RAISE(ABORT,'blocked'); END")
        val failure = runCatching { deleteMessageOperations.destroyMessages(folder, listOf("remove")) }.exceptionOrNull()
        check(failure is android.database.sqlite.SQLiteException)
        assertThat(file.readText()).isEqualTo("keep")
        assertThat(sqliteDatabase.readMessages()).hasSize(1)
        assertThat(sqliteDatabase.readThreads()).hasSize(1)
        assertThat(sqliteDatabase.readMessageParts()).hasSize(1)
    }

    @Test
    fun `destroy message with empty parent messages`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(
            folderId = folderId,
            uid = "empty1",
            empty = true,
            messageIdHeader = "msg001@domain.example",
        )
        val messageId2 = sqliteDatabase.createMessage(
            folderId = folderId,
            uid = "empty2",
            empty = true,
            messageIdHeader = "msg002@domain.example",
        )
        val messageId3 = sqliteDatabase.createMessage(
            folderId = folderId,
            uid = "delete",
            empty = false,
            messageIdHeader = "msg003@domain.example",
        )
        val threadId1 = sqliteDatabase.createThread(messageId = messageId1)
        val threadId2 = sqliteDatabase.createThread(messageId = messageId2, root = threadId1, parent = threadId1)
        sqliteDatabase.createThread(messageId = messageId3, root = threadId1, parent = threadId2)

        deleteMessageOperations.destroyMessages(folderId = folderId, messageServerIds = listOf("delete"))

        assertThat(sqliteDatabase.readMessages()).isEmpty()
        assertThat(sqliteDatabase.readThreads()).isEmpty()
    }

    @Test
    fun `destroy message with empty parent message that has another child`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(
            folderId = folderId,
            uid = "empty",
            empty = true,
            messageIdHeader = "msg001@domain.example",
        )
        val messageId2 = sqliteDatabase.createMessage(
            folderId = folderId,
            uid = "child1",
            empty = false,
            messageIdHeader = "msg002@domain.example",
        )
        val messageId3 = sqliteDatabase.createMessage(
            folderId = folderId,
            uid = "delete",
            empty = false,
            messageIdHeader = "msg003@domain.example",
        )
        val threadId1 = sqliteDatabase.createThread(messageId = messageId1)
        val threadId2 = sqliteDatabase.createThread(messageId = messageId2, root = threadId1, parent = threadId1)
        sqliteDatabase.createThread(messageId = messageId3, root = threadId1, parent = threadId1)

        deleteMessageOperations.destroyMessages(folderId = folderId, messageServerIds = listOf("delete"))

        val messages = sqliteDatabase.readMessages()
        assertThat(messages).hasSize(2)
        assertThat(messages.map { it.id }.toSet()).isEqualTo(setOf(messageId1, messageId2))

        val threads = sqliteDatabase.readThreads()
        assertThat(threads).hasSize(2)
        assertThat(threads.map { it.id }.toSet()).isEqualTo(setOf(threadId1, threadId2))
    }

    @Test
    fun `destroy message with non-empty parent message`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(
            folderId = folderId,
            uid = "parent",
            empty = false,
            messageIdHeader = "msg001@domain.example",
        )
        val messageId2 = sqliteDatabase.createMessage(
            folderId = folderId,
            uid = "delete",
            empty = false,
            messageIdHeader = "msg002@domain.example",
        )
        val threadId1 = sqliteDatabase.createThread(messageId = messageId1)
        sqliteDatabase.createThread(messageId = messageId2, root = threadId1, parent = threadId1)

        deleteMessageOperations.destroyMessages(folderId = folderId, messageServerIds = listOf("delete"))

        val messages = sqliteDatabase.readMessages()
        assertThat(messages).hasSize(1)
        assertThat(messages.first().id).isEqualTo(messageId1)

        val threads = sqliteDatabase.readThreads()
        assertThat(threads).hasSize(1)
        assertThat(threads.first().id).isEqualTo(threadId1)
    }

    @Test
    fun `destroy message without parent message`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(
            folderId = folderId,
            uid = "delete",
            empty = false,
            messageIdHeader = "msg001@domain.example",
        )
        sqliteDatabase.createThread(messageId = messageId1)

        deleteMessageOperations.destroyMessages(folderId = folderId, messageServerIds = listOf("delete"))

        assertThat(sqliteDatabase.readMessages()).isEmpty()
        assertThat(sqliteDatabase.readThreads()).isEmpty()
    }

    @Test
    fun `destroy duplicate UID preserves the first message as a parent and leaves other messages intact`() {
        val folderId = sqliteDatabase.createFolder()
        val first = sqliteDatabase.createMessage(folderId, uid = "duplicate", subject = "First")
        val second = sqliteDatabase.createMessage(folderId, uid = "duplicate", subject = "Second")
        val child = sqliteDatabase.createMessage(folderId, uid = "child", subject = "Child")
        sqliteDatabase.createThread(messageId = first)
        val parentThread = sqliteDatabase.createThread(messageId = first)
        sqliteDatabase.createThread(messageId = child, root = parentThread, parent = parentThread)
        sqliteDatabase.createThread(messageId = second)
        val before = sqliteDatabase.readMessages().associateBy { it.id }
        val threadsBefore = sqliteDatabase.readThreads().toSet()

        deleteMessageOperations.destroyMessages(folderId, listOf("duplicate"))

        val after = sqliteDatabase.readMessages().associateBy { it.id }
        assertThat(after.keys).isEqualTo(before.keys)
        assertThat(after.getValue(first).empty).isEqualTo(1)
        assertThat(after.getValue(first).subject).isNull()
        assertThat(after.getValue(second)).isEqualTo(before.getValue(second))
        assertThat(after.getValue(child)).isEqualTo(before.getValue(child))
        assertThat(sqliteDatabase.readThreads().toSet()).isEqualTo(threadsBefore)
    }

    @Test
    fun `destroy message with child message should convert to empty message`() {
        val folderId = sqliteDatabase.createFolder()
        val messageId1 = sqliteDatabase.createMessage(
            folderId = folderId,
            uid = "delete",
            empty = false,
            messageIdHeader = "msg001@domain.example",
        )
        val messageId2 = sqliteDatabase.createMessage(
            folderId = folderId,
            uid = "child",
            empty = false,
            messageIdHeader = "msg002@domain.example",
        )
        val threadId1 = sqliteDatabase.createThread(messageId = messageId1)
        val threadId2 = sqliteDatabase.createThread(messageId = messageId2, root = threadId1, parent = threadId1)

        deleteMessageOperations.destroyMessages(folderId = folderId, messageServerIds = listOf("delete"))

        val messages = sqliteDatabase.readMessages()
        assertThat(messages).hasSize(2)
        val message1 = messages.first { it.id == messageId1 }
        assertThat(message1.empty).isEqualTo(1)
        assertThat(message1.subject).isNull()
        assertThat(message1.date).isNull()
        assertThat(message1.flags).isNull()
        assertThat(message1.senderList).isNull()
        assertThat(message1.toList).isNull()
        assertThat(message1.ccList).isNull()
        assertThat(message1.bccList).isNull()
        assertThat(message1.replyToList).isNull()
        assertThat(message1.attachmentCount).isNull()
        assertThat(message1.internalDate).isNull()
        assertThat(message1.previewType).isEqualTo("none")
        assertThat(message1.preview).isNull()
        assertThat(message1.mimeType).isNull()
        assertThat(message1.normalizedSubjectHash).isNull()
        assertThat(message1.messagePartId).isNull()
        assertThat(message1.encryptionType).isNull()
        assertThat(messages.firstOrNull { it.id == messageId2 }).isNotNull()

        val threads = sqliteDatabase.readThreads()
        assertThat(threads).hasSize(2)
        assertThat(threads).extracting { it.id }.containsExactlyInAnyOrder(threadId1, threadId2)
    }
}
