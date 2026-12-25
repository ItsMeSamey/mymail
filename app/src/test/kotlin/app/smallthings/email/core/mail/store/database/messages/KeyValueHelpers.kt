package app.smallthings.email.legacy.storage.messages

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.compat.core.android.common.database.getLongOrNull
import app.smallthings.email.compat.core.android.common.database.getStringOrNull
import app.smallthings.email.compat.core.android.common.database.map
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.Header
import app.smallthings.email.legacy.mail.testing.crlf
import app.smallthings.email.legacy.storage.RobolectricTest
import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import java.util.Date
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.After
import org.junit.Before
import org.junit.Test

fun SQLiteDatabase.createExtraValue(
    name: String = "irrelevant",
    text: String? = null,
    number: Long? = null,
): Long {
    val values = ContentValues().apply {
        put("name", name)
        put("value_text", text)
        put("value_integer", number)
    }

    return insert("account_extra_values", null, values)
}

fun SQLiteDatabase.readExtraValues(): List<ExtraValueEntry> {
    val cursor = rawQuery("SELECT * FROM account_extra_values", null)
    return cursor.use {
        cursor.map {
            ExtraValueEntry(
                name = cursor.getStringOrNull("name"),
                text = cursor.getStringOrNull("value_text"),
                number = cursor.getLongOrNull("value_integer"),
            )
        }
    }
}

data class ExtraValueEntry(
    val name: String?,
    val text: String?,
    val number: Long?,
)

fun SQLiteDatabase.createFolderExtraValue(
    folderId: Long,
    name: String = "irrelevant",
    text: String? = null,
    number: Long? = null,
): Long {
    val values = ContentValues().apply {
        put("folder_id", folderId)
        put("name", name)
        put("value_text", text)
        put("value_integer", number)
    }

    return insert("folder_extra_values", null, values)
}

fun SQLiteDatabase.readFolderExtraValues(): List<FolderExtraValueEntry> {
    val cursor = rawQuery("SELECT * FROM folder_extra_values", null)
    return cursor.use {
        cursor.map {
            FolderExtraValueEntry(
                folderId = cursor.getLongOrNull("folder_id"),
                name = cursor.getStringOrNull("name"),
                text = cursor.getStringOrNull("value_text"),
                number = cursor.getLongOrNull("value_integer"),
            )
        }
    }
}

data class FolderExtraValueEntry(
    val folderId: Long?,
    val name: String?,
    val text: String?,
    val number: Long?,
)

class RetrieveMessageOperationsTest : RobolectricTest() {
    private lateinit var sqliteDatabase: SQLiteDatabase
    private lateinit var retrieveMessageOperations: RetrieveMessageOperations

    @Before
    fun setUp() {
        Log.logger = TestLogger()
        sqliteDatabase = createDatabase()
        val lockableDatabase = createLockableDatabaseMock(sqliteDatabase)
        val localMessageUidPrefixProvider = FakeLocalMessageUidPrefixProvider()
        retrieveMessageOperations = RetrieveMessageOperations(lockableDatabase, localMessageUidPrefixProvider)
    }

    @After
    fun tearDown() {
        sqliteDatabase.close()
    }

    @Test
    fun `strict persisted flags match every JVM flag while display skips legacy unknown tokens`() {
        val plans = app.smallthings.email.feature.search.sql.LocalQuery
        for (flag in Flag.entries) {
            assertThat(plans.readFlags(flag.name).toSet()).isEqualTo(setOf(flag))
        }
        assertThat(plans.displayMask("X_BAD_FLAG,SEEN,unknown")).isEqualTo(1 shl Flag.SEEN.ordinal)
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            plans.downloadState("SEEN,unknown", 0)
        }
    }

    @Test
    fun `download windows preserve repetitions, tombstones and missing positions across pages`() {
        val fixture = AttachmentDatabaseFixture(createRandomTempDirectory())
        try {
            val folder = fixture.sqlite.createFolder()
            fixture.sqlite.createMessage(folder, uid = "a", flags = "DELETED,X_DOWNLOADED_PARTIAL")
            fixture.sqlite.createMessage(folder, uid = "a", flags = "DRAFT")
            fixture.sqlite.createMessage(folder, uid = "b", deleted = true)
            val requests = List(500) { "a" } + listOf("missing", "b", "a")
            val rows = RetrieveMessageOperations(fixture.database, FakeLocalMessageUidPrefixProvider())
                .getDownloadFlags(folder, requests)
            assertThat(rows[500]).isNull()
            assertThat(rows[501]?.name).isEqualTo("DELETED")
            assertThat(rows[502]?.name).isEqualTo("DELETED_AND_DOWNLOADED")
            assertThat(rows.take(500).all { it == rows[502] }).isTrue()
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `get message server id of non-existent message`() {
        val messageServerId = retrieveMessageOperations.getMessageServerId(42)

        assertThat(messageServerId).isNull()
    }

    @Test
    fun `get message server id`() {
        sqliteDatabase.createMessage(folderId = 1, uid = "uid1")
        val messageId = sqliteDatabase.createMessage(folderId = 1, uid = "uid2")

        val messageServerId = retrieveMessageOperations.getMessageServerId(messageId)

        assertThat(messageServerId).isEqualTo("uid2")
    }

    @Test
    fun `get message server ids`() {
        val messageId1 = sqliteDatabase.createMessage(folderId = 1, uid = "uid1")
        val messageId2 = sqliteDatabase.createMessage(folderId = 1, uid = "uid2")
        val messageId3 = sqliteDatabase.createMessage(folderId = 1, uid = "uid3")
        val messageId4 = sqliteDatabase.createMessage(folderId = 1, uid = "uid4")
        sqliteDatabase.createMessage(folderId = 1, uid = "uid5")
        val messageIds = listOf(messageId1, messageId2, messageId3, messageId4)

        val databaseIdToServerIdMapping = retrieveMessageOperations.getMessageServerIds(messageIds)

        assertThat(databaseIdToServerIdMapping).isEqualTo(
            mapOf(
                messageId1 to "uid1",
                messageId2 to "uid2",
                messageId3 to "uid3",
                messageId4 to "uid4",
            ),
        )
    }

    @Test
    fun `get all message server ids`() {
        sqliteDatabase.createMessage(folderId = 1, uid = "uid1")
        sqliteDatabase.createMessage(folderId = 1, uid = "K9LOCAL:1")
        sqliteDatabase.createMessage(folderId = 1, uid = "uid3")
        sqliteDatabase.createMessage(folderId = 1, uid = "uid4")

        val messageServerIds = retrieveMessageOperations.getMessageServerIds(folderId = 1)

        assertThat(messageServerIds).isEqualTo(setOf("uid1", "uid3", "uid4"))
    }

    @Test
    fun `check if message is present`() {
        sqliteDatabase.createMessage(folderId = 1, uid = "uid1")

        val result = retrieveMessageOperations.isMessagePresent(folderId = 1, messageServerId = "uid1")

        assertThat(result).isTrue()
    }

    @Test
    fun `check if non-existent message is present`() {
        val result = retrieveMessageOperations.isMessagePresent(folderId = 1, messageServerId = "uid1")

        assertThat(result).isFalse()
    }

    @Test
    fun `nullable flags distinguish an unflagged row from a missing row`() {
        sqliteDatabase.createMessage(folderId = 1, uid = "present")

        assertThat(retrieveMessageOperations.getMessageFlagsOrNull(1, "present")).isEqualTo(emptySet<Flag>())
        assertThat(retrieveMessageOperations.getMessageFlagsOrNull(2, "present")).isNull()
        org.junit.Assert.assertThrows(IllegalStateException::class.java) {
            retrieveMessageOperations.getMessageFlags(2, "present")
        }
    }

    @Test
    fun `get message flags`() {
        sqliteDatabase.createMessage(
            folderId = 1,
            uid = "uid1",
            flags = "DRAFT,RECENT,X_DESTROYED,X_SEND_FAILED,X_SEND_IN_PROGRESS,X_DOWNLOADED_FULL," +
                "X_DOWNLOADED_PARTIAL,X_REMOTE_COPY_STARTED,X_MIGRATED_FROM_V50,X_DRAFT_OPENPGP_INLINE," +
                "X_SUBJECT_DECRYPTED",
            deleted = true,
            read = true,
            flagged = true,
            answered = true,
            forwarded = true,
        )

        val flags = retrieveMessageOperations.getMessageFlags(folderId = 1, messageServerId = "uid1")

        assertThat(flags).isEqualTo(
            setOf(
                Flag.DELETED,
                Flag.SEEN,
                Flag.ANSWERED,
                Flag.FLAGGED,
                Flag.DRAFT,
                Flag.RECENT,
                Flag.FORWARDED,
                Flag.X_DESTROYED,
                Flag.X_SEND_FAILED,
                Flag.X_SEND_IN_PROGRESS,
                Flag.X_DOWNLOADED_FULL,
                Flag.X_DOWNLOADED_PARTIAL,
                Flag.X_REMOTE_COPY_STARTED,
                Flag.X_MIGRATED_FROM_V50,
                Flag.X_DRAFT_OPENPGP_INLINE,
                Flag.X_SUBJECT_DECRYPTED,
            ),
        )
    }

    @Test
    fun `get message flags without any flags set`() {
        sqliteDatabase.createMessage(folderId = 1, uid = "uid1", flags = "")

        val flags = retrieveMessageOperations.getMessageFlags(folderId = 1, messageServerId = "uid1")

        assertThat(flags).isEmpty()
    }

    @Test
    fun `get all message server ids and dates`() {
        sqliteDatabase.createMessage(folderId = 1, uid = "uid1", date = 23)
        sqliteDatabase.createMessage(folderId = 1, uid = "K9LOCAL:1")
        sqliteDatabase.createMessage(folderId = 1, uid = "uid3", date = 42)
        sqliteDatabase.createMessage(folderId = 1, uid = "uid4", deleted = true)

        val result = retrieveMessageOperations.getAllMessagesAndEffectiveDates(folderId = 1)

        assertThat(result).isEqualTo(
            mapOf(
                "uid1" to 23L,
                "uid3" to 42L,
            ),
        )
    }

    @Test
    fun `get headers`() {
        val messagePartId = sqliteDatabase.createMessagePart(
            header = """
                From: <alice@domain.example>
                To: Bob <bob@domain.example>
                Date: Thu, 01 Apr 2021 01:23:45 +0200
                Subject: Test
                Message-Id: <20210401012345.123456789A@domain.example>
            """.trimIndent().crlf(),
        )
        sqliteDatabase.createMessage(folderId = 1, uid = "uid1", messagePartId = messagePartId)

        val headers = retrieveMessageOperations.getHeaders(folderId = 1, messageServerId = "uid1")

        assertThat(headers).isEqualTo(
            listOf(
                Header("From", "<alice@domain.example>"),
                Header("To", "Bob <bob@domain.example>"),
                Header("Date", "Thu, 01 Apr 2021 01:23:45 +0200"),
                Header("Subject", "Test"),
                Header("Message-Id", "<20210401012345.123456789A@domain.example>"),
            ),
        )
    }

    @Test
    fun `get first detail fields in the fixed metadata slots`() {
        val messagePartId = sqliteDatabase.createMessagePart(
            header = """
                From: <alice@domain.example>
                To: Bob <bob@domain.example>
                Date: Thu, 01 Apr 2021 01:23:45 +0200
                Subject: Test
                Message-Id: <20210401012345.123456789A@domain.example>
            """.trimIndent().crlf(),
        )
        sqliteDatabase.createMessage(folderId = 1, uid = "uid1", messagePartId = messagePartId)

        val fields = retrieveMessageOperations.getMessageDetailFields(folderId = 1, messageServerId = "uid1")
        assertThat(fields.toList()).isEqualTo(
            listOf("Thu, 01 Apr 2021 01:23:45 +0200", "<alice@domain.example>", null, null,
                "Bob <bob@domain.example>", null, null),
        )
    }

    @Test
    fun `get oldest message date`() {
        sqliteDatabase.createMessage(folderId = 1, date = 42)
        sqliteDatabase.createMessage(folderId = 1, date = 23)

        val oldestMessageDate = retrieveMessageOperations.getOldestMessageDate(folderId = 1)

        assertThat(oldestMessageDate).isEqualTo(Date(23))
    }

    @Test
    fun `get oldest message date without any messages in the store`() {
        val oldestMessageDate = retrieveMessageOperations.getOldestMessageDate(folderId = 1)

        assertThat(oldestMessageDate).isNull()
    }
}
