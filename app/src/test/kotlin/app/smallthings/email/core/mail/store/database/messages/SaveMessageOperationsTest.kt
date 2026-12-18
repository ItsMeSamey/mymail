package app.smallthings.email.legacy.storage.messages

import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.compat.legacy.mailstore.SaveMessageData
import app.smallthings.email.compat.legacy.message.extractors.PreviewResult
import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.startsWith
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.Multipart
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.testing.message.buildMessage
import app.smallthings.email.legacy.message.extractors.BasicPartInfoExtractor
import app.smallthings.email.legacy.storage.RobolectricTest
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import java.util.Stack
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.logging.Log
import net.thunderbird.components.core.logging.testing.TestLogger
import app.smallthings.email.feature.account.AccountIdFactory
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock

class SaveMessageOperationsTest : RobolectricTest() {

    private val accountId = AccountIdFactory.create()
    private var localMessageUidProvider = FakeLocalMessageUidPrefixProvider()

    private val messagePartDirectory = createRandomTempDirectory()
    private lateinit var fixture: AttachmentDatabaseFixture
    private lateinit var sqliteDatabase: SQLiteDatabase
    private lateinit var saveMessageOperations: SaveMessageOperations

    @Before
    fun setUp() {
        Log.logger = TestLogger()

        fixture = AttachmentDatabaseFixture(messagePartDirectory)
        sqliteDatabase = fixture.sqlite
        val lockableDatabase = fixture.database
        val attachmentFileManager = AttachmentFileManager(fixture.files, mock())
        val basicPartInfoExtractor = BasicPartInfoExtractor()
        saveMessageOperations = SaveMessageOperations(
            lockableDatabase,
            attachmentFileManager,
            basicPartInfoExtractor,
            accountId,
            localMessageUidProvider,
        )
    }

    @After
    fun tearDown() {
        fixture.close()
    }

    @Test
    fun `save message with text_plain body`() {
        val messageData = buildMessage {
            header("Subject", "Test Message")
            header("From", "alice@domain.example")
            header("To", "Bob <bob@domain.example>")
            header("Cc", "<cloe@domain.example>")
            header("Date", "Mon, 12 Apr 2021 03:42:00 +0200")
            header("Message-ID", "<msg0001@domain.example>")

            textBody("Text")
        }.apply {
            setFlag(Flag.FLAGGED, true)
            setFlag(Flag.SEEN, true)
            setFlag(Flag.ANSWERED, true)
            setFlag(Flag.FORWARDED, true)
        }.toSaveMessageData(
            previewResult = PreviewResult.text("Preview"),
        )

        saveMessageOperations.saveRemoteMessage(folderId = 1, messageServerId = "uid1", messageData)

        val messages = sqliteDatabase.readMessages()
        assertThat(messages).hasSize(1)
        val message = messages.first()
        with(message) {
            assertThat(deleted).isEqualTo(0)
            assertThat(folderId).isEqualTo(1)
            assertThat(uid).isEqualTo("uid1")
            assertThat(subject).isEqualTo("Test Message")
            assertThat(date).isEqualTo(1618191720000L)
            assertThat(internalDate).isEqualTo(1618191720000L)
            assertThat(flags).isEqualTo("X_DOWNLOADED_FULL")
            assertThat(senderList).isEqualTo("alice@domain.example")
            assertThat(toList).isEqualTo(Address.pack(Address.parse("Bob <bob@domain.example>")))
            assertThat(ccList).isEqualTo("cloe@domain.example")
            assertThat(bccList).isEqualTo("")
            assertThat(replyToList).isEqualTo("")
            assertThat(attachmentCount).isEqualTo(0)
            assertThat(messageId).isEqualTo("<msg0001@domain.example>")
            assertThat(previewType).isEqualTo("text")
            assertThat(preview).isEqualTo("Preview")
            assertThat(mimeType).isEqualTo("text/plain")
            assertThat(empty).isEqualTo(0)
            assertThat(read).isEqualTo(1)
            assertThat(flagged).isEqualTo(1)
            assertThat(answered).isEqualTo(1)
            assertThat(forwarded).isEqualTo(1)
            assertThat(encryptionType).isNull()
        }

        val messageParts = sqliteDatabase.readMessageParts()
        assertThat(messageParts).hasSize(1)
        val messagePart = messageParts.first()
        with(messagePart) {
            assertThat(type).isEqualTo(MessagePartType.UNKNOWN)
            assertThat(root).isEqualTo(messagePart.id)
            assertThat(parent).isEqualTo(-1)
            assertThat(seq).isEqualTo(0)
            assertThat(mimeType).isEqualTo("text/plain")
            assertThat(displayName).isEqualTo("noname.txt")
            assertThat(header?.toString(Charsets.UTF_8)).isEqualTo(messageData.message.header())
            assertThat(encoding).isEqualTo("quoted-printable")
            assertThat(charset).isNull()
            assertThat(dataLocation).isEqualTo(DataLocation.IN_DATABASE)
            assertThat(decodedBodySize).isEqualTo(4)
            assertThat(data?.toString(Charsets.UTF_8)).isEqualTo("Text")
            assertThat(preamble).isNull()
            assertThat(epilogue).isNull()
            assertThat(boundary).isNull()
            assertThat(contentId).isNull()
            assertThat(serverExtra).isNull()
        }

        val threads = sqliteDatabase.readThreads()
        assertThat(threads).hasSize(1)
        val thread = threads.first()
        with(thread) {
            assertThat(messageId).isEqualTo(message.id)
            assertThat(root).isEqualTo(id)
            assertThat(parent).isNull()
        }
    }

    @Test
    fun `save message with multipart body`() {
        val messageData = buildMessage {
            multipart("alternative") {
                bodyPart("text/plain") {
                    textBody("plain")
                }
                bodyPart("text/html") {
                    textBody("html")
                }
            }
        }.toSaveMessageData()

        saveMessageOperations.saveRemoteMessage(folderId = 1, messageServerId = "uid1", messageData)

        val messages = sqliteDatabase.readMessages()
        assertThat(messages).hasSize(1)

        val messageParts = sqliteDatabase.readMessageParts()
        assertThat(messageParts).hasSize(3)

        val rootMessagePart = messageParts.first { it.seq == 0 }
        with(rootMessagePart) {
            assertThat(type).isEqualTo(MessagePartType.UNKNOWN)
            assertThat(root).isEqualTo(id)
            assertThat(parent).isEqualTo(-1)
            assertThat(mimeType).isEqualTo("multipart/alternative")
            assertThat(displayName).isNull()
            assertThat(header?.toString(Charsets.UTF_8)).isEqualTo(messageData.message.header())
            assertThat(encoding).isNull()
            assertThat(charset).isNull()
            assertThat(dataLocation).isEqualTo(DataLocation.CHILD_PART_CONTAINS_DATA)
            assertThat(decodedBodySize).isNull()
            assertThat(data).isNull()
            assertThat(preamble).isNull()
            assertThat(epilogue).isNull()
            assertThat(boundary).isEqualTo(messageData.message.boundary())
            assertThat(contentId).isNull()
            assertThat(serverExtra).isNull()
        }

        val textPlainMessagePart = messageParts.first { it.seq == 1 }
        with(textPlainMessagePart) {
            assertThat(type).isEqualTo(MessagePartType.UNKNOWN)
            assertThat(root).isEqualTo(rootMessagePart.id)
            assertThat(parent).isEqualTo(rootMessagePart.id)
            assertThat(mimeType).isEqualTo("text/plain")
            assertThat(displayName).isEqualTo("noname.txt")
            assertThat(header).isNotNull()
            assertThat(encoding).isEqualTo("quoted-printable")
            assertThat(charset).isNull()
            assertThat(dataLocation).isEqualTo(DataLocation.IN_DATABASE)
            assertThat(decodedBodySize).isEqualTo(5)
            assertThat(data?.toString(Charsets.UTF_8)).isEqualTo("plain")
            assertThat(preamble).isNull()
            assertThat(epilogue).isNull()
            assertThat(boundary).isNull()
            assertThat(contentId).isNull()
            assertThat(serverExtra).isNull()
        }

        val textHtmlMessagePart = messageParts.first { it.seq == 2 }
        with(textHtmlMessagePart) {
            assertThat(type).isEqualTo(MessagePartType.UNKNOWN)
            assertThat(root).isEqualTo(rootMessagePart.id)
            assertThat(parent).isEqualTo(rootMessagePart.id)
            assertThat(mimeType).isEqualTo("text/html")
            assertThat(displayName).isEqualTo("noname.html")
            assertThat(header).isNotNull()
            assertThat(encoding).isEqualTo("quoted-printable")
            assertThat(charset).isNull()
            assertThat(dataLocation).isEqualTo(DataLocation.IN_DATABASE)
            assertThat(decodedBodySize).isEqualTo(4)
            assertThat(data?.toString(Charsets.UTF_8)).isEqualTo("html")
            assertThat(preamble).isNull()
            assertThat(epilogue).isNull()
            assertThat(boundary).isNull()
            assertThat(contentId).isNull()
            assertThat(serverExtra).isNull()
        }
    }

    @Test
    fun `save message into existing thread`() {
        val messageId1 = sqliteDatabase.createMessage(
            folderId = 1,
            empty = true,
            messageIdHeader = "<msg0001@domain.example>",
        )
        val messageId2 = sqliteDatabase.createMessage(
            folderId = 1,
            empty = true,
            messageIdHeader = "<msg0002@domain.example>",
        )
        val messageId3 = sqliteDatabase.createMessage(
            folderId = 1,
            empty = false,
            messageIdHeader = "<msg0003@domain.example>",
        )
        val threadId1 = sqliteDatabase.createThread(messageId1)
        val threadId2 = sqliteDatabase.createThread(messageId2, root = threadId1, parent = threadId1)
        val threadId3 = sqliteDatabase.createThread(messageId3, root = threadId1, parent = threadId2)
        val messageData = buildMessage {
            header("Message-ID", "<msg0002@domain.example>")
            header("In-Reply-To", "<msg0001@domain.example>")

            textBody()
        }.toSaveMessageData()

        saveMessageOperations.saveRemoteMessage(folderId = 1, messageServerId = "uid1", messageData)

        val threads = sqliteDatabase.readThreads()
        assertThat(threads).hasSize(3)

        assertThat(threads.first { it.id == threadId1 }).isEqualTo(
            ThreadEntry(
                id = threadId1,
                messageId = messageId1,
                root = threadId1,
                parent = null,
            ),
        )

        assertThat(threads.first { it.id == threadId2 }).isEqualTo(
            ThreadEntry(
                id = threadId2,
                messageId = messageId2,
                root = threadId1,
                parent = threadId1,
            ),
        )

        assertThat(threads.first { it.id == threadId3 }).isEqualTo(
            ThreadEntry(
                id = threadId3,
                messageId = messageId3,
                root = threadId1,
                parent = threadId2,
            ),
        )
    }

    @Test
    fun `save message with references header should create empty messages`() {
        val messageData = buildMessage {
            header("Message-ID", "<msg0003@domain.example>")
            header("In-Reply-To", "<msg0002@domain.example>")
            header("References", "<msg0001@domain.example> <msg0002@domain.example>")

            textBody()
        }.toSaveMessageData()

        saveMessageOperations.saveRemoteMessage(folderId = 1, messageServerId = "uid1", messageData)

        val messages = sqliteDatabase.readMessages()
        assertThat(messages).hasSize(3)

        val threads = sqliteDatabase.readThreads()
        assertThat(threads).hasSize(3)

        val thread1 = threads.first { it.id == it.root }
        val message1 = messages.first { it.id == thread1.messageId }
        assertThat(message1.empty).isEqualTo(1)

        val thread2 = threads.first { it.parent == thread1.id }
        val message2 = messages.first { it.id == thread2.messageId }
        assertThat(message2.empty).isEqualTo(1)

        val thread3 = threads.first { it.parent == thread2.id }
        val message3 = messages.first { it.id == thread3.messageId }
        assertThat(message3.empty).isEqualTo(0)
        assertThat(message3.uid).isEqualTo("uid1")
    }

    @Test
    fun `save message with server ID already existing in MessageStore should replace that message`() {
        val existingMessageData = buildMessage {
            multipart("alternative") {
                bodyPart("text/plain") {
                    textBody("plain")
                }
                bodyPart("text/html") {
                    textBody("html")
                }
            }
        }.toSaveMessageData()
        saveMessageOperations.saveRemoteMessage(folderId = 1, messageServerId = "uid1", existingMessageData)
        val messageData = buildMessage {
            textBody("new")
        }.toSaveMessageData()

        saveMessageOperations.saveRemoteMessage(folderId = 1, messageServerId = "uid1", messageData)

        val messages = sqliteDatabase.readMessages()
        assertThat(messages).hasSize(1)

        val messageParts = sqliteDatabase.readMessageParts()
        assertThat(messageParts).hasSize(1)

        val messagePart = messageParts.first()
        with(messagePart) {
            assertThat(type).isEqualTo(MessagePartType.UNKNOWN)
            assertThat(root).isEqualTo(messagePart.id)
            assertThat(parent).isEqualTo(-1)
            assertThat(mimeType).isEqualTo("text/plain")
            assertThat(displayName).isEqualTo("noname.txt")
            assertThat(header).isNotNull()
            assertThat(encoding).isEqualTo("quoted-printable")
            assertThat(charset).isNull()
            assertThat(dataLocation).isEqualTo(DataLocation.IN_DATABASE)
            assertThat(decodedBodySize).isEqualTo(3)
            assertThat(data?.toString(Charsets.UTF_8)).isEqualTo("new")
            assertThat(preamble).isNull()
            assertThat(epilogue).isNull()
            assertThat(boundary).isNull()
            assertThat(contentId).isNull()
            assertThat(serverExtra).isNull()
        }

        val threads = sqliteDatabase.readThreads()
        assertThat(threads).hasSize(1)

        val thread = threads.first()
        val message = messages.first()
        assertThat(thread.root).isEqualTo(thread.id)
        assertThat(thread.parent).isNull()
        assertThat(thread.messageId).isEqualTo(message.id)
    }

    @Test
    fun `replace envelope message with full message should preserve thread entry`() {
        // Arrange: simulate remote search saving a message as ENVELOPE (no body)
        val envelopeMessageData = buildMessage {
            header("Message-ID", "<msg0001@domain.example>")
            header("Subject", "Search Result")
        }.toSaveMessageData(
            downloadState = MessageDownloadState.ENVELOPE,
        )
        saveMessageOperations.saveRemoteMessage(folderId = 1, messageServerId = "uid1", envelopeMessageData)

        val threadsBeforeReplace = sqliteDatabase.readThreads()
        assertThat(threadsBeforeReplace).hasSize(1)
        val threadBeforeReplace = threadsBeforeReplace.first()

        // Act: simulate sync re-downloading the same message as FULL
        val fullMessageData = buildMessage {
            header("Message-ID", "<msg0001@domain.example>")
            header("Subject", "Search Result")
            textBody("Full body content")
        }.toSaveMessageData(
            downloadState = MessageDownloadState.FULL,
        )
        saveMessageOperations.saveRemoteMessage(folderId = 1, messageServerId = "uid1", fullMessageData)

        // Assert: thread entry must still exist and point to the same message
        val messages = sqliteDatabase.readMessages()
        assertThat(messages).hasSize(1)
        val message = messages.first()
        assertThat(message.flags).isEqualTo("X_DOWNLOADED_FULL")

        val threads = sqliteDatabase.readThreads()
        assertThat(threads).hasSize(1)
        val thread = threads.first()
        assertThat(thread.id).isEqualTo(threadBeforeReplace.id)
        assertThat(thread.messageId).isEqualTo(message.id)
        assertThat(thread.root).isEqualTo(thread.id)
        assertThat(thread.parent).isNull()
    }

    @Test
    fun `save local message`() {
        val messageData = buildMessage {
            textBody("local")
        }.toSaveMessageData(
            subject = "Provided subject",
            date = 1618191720000L,
            internalDate = 1618191720000L,
            previewResult = PreviewResult.text("Preview"),
        )

        val newMessageId = saveMessageOperations.saveLocalMessage(folderId = 1, messageData, existingMessageId = null)

        val messages = sqliteDatabase.readMessages()
        assertThat(messages).hasSize(1)

        val message = messages.first()
        with(message) {
            assertThat(id).isEqualTo(newMessageId)
            assertThat(deleted).isEqualTo(0)
            assertThat(folderId).isEqualTo(1)
            assertThat(uid).isNotNull().startsWith(localMessageUidProvider.get())
            assertThat(subject).isEqualTo("Provided subject")
            assertThat(date).isEqualTo(1618191720000L)
            assertThat(internalDate).isEqualTo(1618191720000L)
            assertThat(flags).isEqualTo("X_DOWNLOADED_FULL")
            assertThat(senderList).isEqualTo("")
            assertThat(toList).isEqualTo("")
            assertThat(ccList).isEqualTo("")
            assertThat(bccList).isEqualTo("")
            assertThat(replyToList).isEqualTo("")
            assertThat(attachmentCount).isEqualTo(0)
            assertThat(messageId).isNull()
            assertThat(previewType).isEqualTo("text")
            assertThat(preview).isEqualTo("Preview")
            assertThat(mimeType).isEqualTo("text/plain")
            assertThat(empty).isEqualTo(0)
            assertThat(read).isEqualTo(0)
            assertThat(flagged).isEqualTo(0)
            assertThat(answered).isEqualTo(0)
            assertThat(forwarded).isEqualTo(0)
            assertThat(encryptionType).isNull()
        }

        val messageParts = sqliteDatabase.readMessageParts()
        assertThat(messageParts).hasSize(1)

        val messagePart = messageParts.first()
        with(messagePart) {
            assertThat(type).isEqualTo(MessagePartType.UNKNOWN)
            assertThat(root).isEqualTo(messagePart.id)
            assertThat(parent).isEqualTo(-1)
            assertThat(mimeType).isEqualTo("text/plain")
            assertThat(displayName).isEqualTo("noname.txt")
            assertThat(header).isNotNull()
            assertThat(encoding).isEqualTo("quoted-printable")
            assertThat(charset).isNull()
            assertThat(dataLocation).isEqualTo(DataLocation.IN_DATABASE)
            assertThat(decodedBodySize).isEqualTo(5)
            assertThat(data?.toString(Charsets.UTF_8)).isEqualTo("local")
            assertThat(preamble).isNull()
            assertThat(epilogue).isNull()
            assertThat(boundary).isNull()
            assertThat(contentId).isNull()
            assertThat(serverExtra).isNull()
        }

        val threads = sqliteDatabase.readThreads()
        assertThat(threads).hasSize(1)

        val thread = threads.first()
        assertThat(thread.root).isEqualTo(thread.id)
        assertThat(thread.parent).isNull()
        assertThat(thread.messageId).isEqualTo(message.id)
    }

    @Test
    fun `replace local message`() {
        val existingMessageData = buildMessage {
            multipart("alternative") {
                bodyPart("text/plain") {
                    textBody("plain")
                }
                bodyPart("text/html") {
                    textBody("html")
                }
            }
        }.toSaveMessageData()
        val existingMessageId = saveMessageOperations.saveLocalMessage(
            folderId = 1,
            existingMessageData,
            existingMessageId = null,
        )
        val messageData = buildMessage {
            textBody("new")
        }.toSaveMessageData()

        val newMessageId = saveMessageOperations.saveLocalMessage(folderId = 1, messageData, existingMessageId)

        val messages = sqliteDatabase.readMessages()
        assertThat(messages).hasSize(1)

        assertThat(messages.first().id).isEqualTo(newMessageId)

        val messageParts = sqliteDatabase.readMessageParts()
        assertThat(messageParts).hasSize(1)

        val messagePart = messageParts.first()
        with(messagePart) {
            assertThat(type).isEqualTo(MessagePartType.UNKNOWN)
            assertThat(root).isEqualTo(messagePart.id)
            assertThat(parent).isEqualTo(-1)
            assertThat(mimeType).isEqualTo("text/plain")
            assertThat(displayName).isEqualTo("noname.txt")
            assertThat(header).isNotNull()
            assertThat(encoding).isEqualTo("quoted-printable")
            assertThat(charset).isNull()
            assertThat(dataLocation).isEqualTo(DataLocation.IN_DATABASE)
            assertThat(decodedBodySize).isEqualTo(3)
            assertThat(data?.toString(Charsets.UTF_8)).isEqualTo("new")
            assertThat(preamble).isNull()
            assertThat(epilogue).isNull()
            assertThat(boundary).isNull()
            assertThat(contentId).isNull()
            assertThat(serverExtra).isNull()
        }

        val threads = sqliteDatabase.readThreads()
        assertThat(threads).hasSize(1)

        val thread = threads.first()
        val message = messages.first()
        assertThat(thread.root).isEqualTo(thread.id)
        assertThat(thread.parent).isNull()
        assertThat(thread.messageId).isEqualTo(message.id)
    }

    @Test
    fun `outer rollback removes only the newly staged MIME file`() {
        val folder = sqliteDatabase.createFolder()
        val data = buildMessage { textBody("large body ".repeat(2048)) }.toSaveMessageData()
        assertThrows(IllegalStateException::class.java) {
            fixture.database.execute<Unit>(true) {
                saveMessageOperations.saveRemoteMessage(folder, "body", data)
                val id = checkNotNull(sqliteDatabase.readMessageParts().single().id)
                check(File(messagePartDirectory, id.toString()).isFile)
                error("Synthetic outer rollback")
            }
        }
        assertThat(sqliteDatabase.readMessageParts()).hasSize(0)
        assertThat(messagePartDirectory.list().orEmpty().size).isEqualTo(0)
    }

    @Test
    fun `replacement cannot reuse retired disk part ID while outer transaction can roll back`() {
        val existing = buildMessage { textBody("original ".repeat(2048)) }.toSaveMessageData()
        val new = buildMessage { textBody("replacement ".repeat(2048)) }.toSaveMessageData()
        val folder = sqliteDatabase.createFolder()
        saveMessageOperations.saveRemoteMessage(folder, "fixture", existing)
        val oldPart = sqliteDatabase.readMessageParts().single()
        assertThat(oldPart.dataLocation).isEqualTo(DataLocation.ON_DISK)
        val oldPartId = checkNotNull(oldPart.id)
        val oldFile = File(messagePartDirectory, oldPartId.toString())
        val oldBytes = oldFile.readBytes().toList()

        assertThrows(IllegalStateException::class.java) {
            fixture.database.execute<Unit>(true) {
                saveMessageOperations.saveRemoteMessage(folder, "fixture", new)
                val replacement = sqliteDatabase.readMessageParts().single()
                assertThat(checkNotNull(replacement.id) > oldPartId).isEqualTo(true)
                assertThat(oldFile.readBytes().toList()).isEqualTo(oldBytes)
                error("Synthetic outer rollback")
            }
        }

        assertThat(sqliteDatabase.readMessageParts().single().id).isEqualTo(oldPartId)
        assertThat(oldFile.readBytes().toList()).isEqualTo(oldBytes)
        saveMessageOperations.saveRemoteMessage(folder, "fixture", new)
        val replacement = sqliteDatabase.readMessageParts().single()
        val replacementFile = File(messagePartDirectory, replacement.id.toString())
        assertThat(replacementFile.readText().startsWith("replacement")).isEqualTo(true)
        assertFalse(oldFile.exists())
    }

    @Test
    fun `ignored replacement rolls back files, message and plaintext index`() {
        val folder = sqliteDatabase.createFolder()
        val original = buildMessage { textBody("original ".repeat(2048)) }
            .toSaveMessageData(textForSearchIndex = "syntheticold")
        val incoming = buildMessage { textBody("incoming ".repeat(2048)) }.toSaveMessageData()
        saveMessageOperations.saveRemoteMessage(folder, "fixture", original)
        val before = sqliteDatabase.readMessages().single()
        val file = File(messagePartDirectory, checkNotNull(before.messagePartId).toString())
        val bytes = file.readBytes().toList()

        sqliteDatabase.execSQL(
            "CREATE TRIGGER ignore_revision BEFORE UPDATE OF subject ON messages BEGIN SELECT RAISE(IGNORE); END",
        )
        assertThrows(IllegalStateException::class.java) {
            saveMessageOperations.saveRemoteMessage(folder, "fixture", incoming)
        }
        assertThat(sqliteDatabase.readMessages().single()).isEqualTo(before)
        assertThat(file.readBytes().toList()).isEqualTo(bytes)
        assertThat(messagePartDirectory.list().orEmpty().size).isEqualTo(1)
        sqliteDatabase.rawQuery("SELECT fulltext FROM messages_fulltext WHERE docid=?", arrayOf(before.id.toString())).use {
            check(it.moveToFirst())
            assertThat(it.getString(0)).isEqualTo("syntheticold")
        }
    }

    @Test
    fun `bound publication preserves flag edits made while remote body was in flight`() {
        val folder = sqliteDatabase.createFolder()
        val partial = buildMessage { textBody("cached") }.toSaveMessageData(downloadState = MessageDownloadState.PARTIAL)
        saveMessageOperations.saveRemoteMessage(folder, "17", partial)
        val original = sqliteDatabase.readMessages().single()
        sqliteDatabase.execSQL("INSERT INTO compose_draft_revision(draft_id,root,revision) VALUES (?,?,?)",
            arrayOf<Any>(original.id!!, original.messagePartId!!, "before-fetch"))
        val full = buildMessage { textBody("downloaded") }.apply { uid = "17" }.toSaveMessageData(downloadState = MessageDownloadState.FULL)
        sqliteDatabase.execSQL("UPDATE messages SET read=1, flagged=1, answered=1, forwarded=1, flags='X_DOWNLOADED_PARTIAL,DRAFT'")

        val saved = saveMessageOperations.replaceDownloadedMessage(folder, "17", original.id!!, original.messagePartId!!, "before-fetch", full) {
            check(sqliteDatabase.inTransaction())
            true
        }

        assertThat(saved).isEqualTo(true)
        val result = sqliteDatabase.readMessages().single()
        assertThat(result.id).isEqualTo(original.id)
        assertThat(listOf(result.read, result.flagged, result.answered, result.forwarded)).isEqualTo(listOf(1, 1, 1, 1))
        assertThat(result.flags?.split(',')?.toSet()).isEqualTo(setOf("DRAFT", "X_DOWNLOADED_FULL"))
        assertThat(sqliteDatabase.readMessageParts().single().data?.toString(Charsets.UTF_8)).isEqualTo("downloaded")
    }

    @Test
    fun `bound publication cannot replace moved deleted empty remapped or replaced messages`() {
        val folder = sqliteDatabase.createFolder()
        val partial = buildMessage { textBody("cached") }.toSaveMessageData(downloadState = MessageDownloadState.PARTIAL)
        saveMessageOperations.saveRemoteMessage(folder, "17", partial)
        val original = sqliteDatabase.readMessages().single()
        sqliteDatabase.execSQL("INSERT INTO compose_draft_revision(draft_id,root,revision) VALUES (?,?,?)",
            arrayOf<Any>(original.id!!, original.messagePartId!!, "before-fetch"))
        val full = buildMessage { textBody("downloaded") }.apply { uid = "17" }.toSaveMessageData(downloadState = MessageDownloadState.FULL)
        fun reject(stillCurrent: () -> Boolean) {
            val before = sqliteDatabase.readMessages()
            assertFalse(saveMessageOperations.replaceDownloadedMessage(folder, "17", original.id!!, original.messagePartId!!, "before-fetch", full, stillCurrent))
            assertThat(sqliteDatabase.readMessages()).isEqualTo(before)
        }
        // The bound account, folder mapping, epoch or source revision changed after FETCH began.
        reject { check(sqliteDatabase.inTransaction()); false }
        fun staleRow() = reject { error("stale row reached further validation") }
        sqliteDatabase.execSQL("UPDATE messages SET deleted=1")
        staleRow()
        sqliteDatabase.execSQL("UPDATE messages SET deleted=0, empty=1")
        staleRow()
        sqliteDatabase.execSQL("UPDATE messages SET empty=0, uid='18'")
        staleRow()
        sqliteDatabase.execSQL("UPDATE messages SET uid='17', folder_id=?", arrayOf(sqliteDatabase.createFolder()))
        staleRow()
        sqliteDatabase.execSQL("UPDATE messages SET folder_id=?", arrayOf(folder))
        saveMessageOperations.saveRemoteMessage(folder, "17", partial)
        staleRow()
        sqliteDatabase.execSQL("DELETE FROM messages")
        staleRow()
        saveMessageOperations.saveRemoteMessage(folder, "17", partial)
        staleRow()
    }

    @Test
    fun `identical small MIME and headers cannot reuse a fetch generation even if both SQLite IDs recur`() {
        val folder = sqliteDatabase.createFolder()
        val partial = buildMessage { header("Subject", "same"); textBody("same") }
            .toSaveMessageData(downloadState = MessageDownloadState.PARTIAL)
        val full = buildMessage { textBody("stale result") }.apply { uid = "17" }.toSaveMessageData(downloadState = MessageDownloadState.FULL)
        saveMessageOperations.saveRemoteMessage(folder, "17", partial)
        val original = sqliteDatabase.readMessages().single()
        val id = original.id!!
        val root = original.messagePartId!!
        fun bind() = sqliteDatabase.execSQL("INSERT INTO compose_draft_revision(draft_id,root,revision) VALUES (?,?,?)",
            arrayOf<Any>(id, root, "before-fetch"))
        fun assertNoPublication() {
            val current = sqliteDatabase.readMessages().single()
            assertThat(current.id).isEqualTo(id)
            assertThat(current.messagePartId).isEqualTo(root)
            assertFalse(saveMessageOperations.replaceDownloadedMessage(folder, "17", id, root, "before-fetch", full) { true })
            assertThat(sqliteDatabase.readMessages().single()).isEqualTo(current)
        }
        bind()
        saveMessageOperations.saveRemoteMessage(folder, "17", partial)
        assertNoPublication()
        bind()
        sqliteDatabase.execSQL("DELETE FROM messages")
        sqliteDatabase.execSQL("DELETE FROM message_parts")
        saveMessageOperations.saveRemoteMessage(folder, "17", partial)
        assertNoPublication()
    }

    @Test
    fun `same UID replacement with unindexable body removes previous plaintext search match`() {
        val folder = sqliteDatabase.createFolder()
        val existing = buildMessage { textBody("syntheticpreviousbody") }
            .toSaveMessageData(textForSearchIndex = "syntheticpreviousbody")
        val replacement = buildMessage { textBody("opaque body") }
            .toSaveMessageData(encryptionType = "fixture encrypted")
        fun searchIds(): List<Long> = sqliteDatabase.rawQuery(
            "SELECT docid FROM messages_fulltext WHERE fulltext MATCH ?",
            arrayOf("syntheticpreviousbody"),
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) }
        }

        saveMessageOperations.saveRemoteMessage(folder, "same uid", existing)
        val id = checkNotNull(sqliteDatabase.readMessages().single().id)
        assertThat(searchIds()).isEqualTo(listOf(id))

        saveMessageOperations.saveRemoteMessage(folder, "same uid", replacement)

        assertThat(sqliteDatabase.readMessages().single().id).isEqualTo(id)
        assertThat(searchIds()).isEqualTo(emptyList())
    }

    private fun Message.toSaveMessageData(
        subject: String? = getSubject(),
        date: Long = sentDate?.time ?: System.currentTimeMillis(),
        internalDate: Long = date,
        downloadState: MessageDownloadState = getDownloadState(),
        attachmentCount: Int = 0,
        previewResult: PreviewResult = PreviewResult.none(),
        textForSearchIndex: String? = null,
        encryptionType: String? = null,
    ): SaveMessageData {
        return SaveMessageData(
            message = this,
            subject,
            date,
            internalDate,
            downloadState,
            attachmentCount,
            previewResult,
            textForSearchIndex,
            encryptionType,
        )
    }

    private fun Message.getDownloadState(): MessageDownloadState {
        if (body == null) return MessageDownloadState.ENVELOPE

        val stack = Stack<Part>()
        stack.push(this)

        while (stack.isNotEmpty()) {
            val part = stack.pop()
            when (val body = part.body) {
                null -> return MessageDownloadState.PARTIAL
                is Multipart -> {
                    for (i in 0 until body.count) {
                        stack.push(body.getBodyPart(i))
                    }
                }
            }
        }

        return MessageDownloadState.FULL
    }

    private fun Message.header(): String {
        val outputStream = ByteArrayOutputStream()
        writeHeaderTo(outputStream)
        return outputStream.toString("UTF-8")
    }

    private fun Message.boundary(): String? = (body as Multipart).boundary
}
