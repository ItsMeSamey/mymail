package app.smallthings.email.legacy.storage.messages

import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mailstore.StorageFilesProvider
import java.io.File
import app.smallthings.email.legacy.storage.RobolectricTest
import app.smallthings.email.legacy.ui.settings.general.StorageCategory
import java.nio.file.Files
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.After
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import org.junit.Before
import org.junit.Test

class ManagedMailPartsTest : RobolectricTest() {
    private val dir = createRandomTempDirectory()
    private lateinit var fixture: AttachmentDatabaseFixture
    private val db get() = fixture.sqlite
    private val account = UiFakeLegacyAccount.create().copy(isFinishedSetup = true)
    private val category = StorageCategory.ATTACHMENTS
    private lateinit var owner: ManagedMailParts
    private var folder = 0L
    private var root = 0L
    private var message = 0L

    @Before fun setup() {
        Log.logger = TestLogger()
        fixture = AttachmentDatabaseFixture(dir)
        owner = ManagedMailParts(fixture.database, fixture.files) { account }
        folder = db.createFolder(serverId = "INBOX", isLocalOnly = false)
        db.createFolderExtraValue(folder, "imapUidValidity", number = 12L)
        root = db.createMessagePart(mimeType = "multipart/mixed", root = null as Long?, dataLocation = 3)
        message = db.createMessage(folder, uid = "13", flags = "X_DOWNLOADED_FULL", messagePartId = root)
    }
    @After fun cleanup() = fixture.close()

    private fun attachment(section: String): Long {
        val id = db.createMessagePart(root = root.toInt(), displayName = "sample.pdf", mimeType = "application/pdf",
            serverExtra = section, dataLocation = 2, directory = dir)
        dir.resolve(id.toString()).writeText("fixture-$section")
        return id
    }
    private fun row(id: Long) = owner.batch(0,100).single { it.id == id }
    private fun flags() = db.readMessages().single().flags

    @Test fun diskCatalogResolvesOneAccountDirectoryAndPreservesTextDispositions() = kotlinx.coroutines.runBlocking {
        val pdf = attachment("1")
        val body = attachment("2")
        val textAttachment = attachment("3")
        db.execSQL("UPDATE message_parts SET mime_type='TEXT/HTML', display_name=NULL, header=NULL WHERE id=?",
            arrayOf(body))
        db.execSQL("UPDATE message_parts SET mime_type='text/plain', display_name=NULL, header=? WHERE id=?",
            arrayOf<Any>("Content-Disposition: attachment".toByteArray(), textAttachment))
        var directoryReads = 0
        val paths = object : StorageFilesProvider {
            override fun getDatabaseFile(): File = fixture.files.getDatabaseFile()
            override fun getAttachmentDirectory(): File {
                directoryReads++
                return fixture.files.getAttachmentDirectory()
            }
        }
        val catalog = ManagedMailParts({ error("Expected read-only catalog") }, paths) { account }
        val entries = mutableMapOf<File, StorageCategory>()
        catalog.visitDiskCategories { path, category -> entries[path] = category }
        assertThat(entries).isEqualTo(mapOf(dir.resolve(pdf.toString()) to StorageCategory.ATTACHMENTS,
            dir.resolve(body.toString()) to StorageCategory.OFFLINE_MESSAGES,
            dir.resolve(textAttachment.toString()) to StorageCategory.ATTACHMENTS))
        assertThat(directoryReads).isEqualTo(1)
    }

    @Test fun selectingSiblingsRetiresOnlyThoseCopiesAndKeepsReaderFlagsAndMetadata() {
        val first = attachment("2")
        val second = attachment("3")
        val third = attachment("4")
        val handles = listOf(first,second,third).map { owner.item(row(it)) }
        db.execSQL("UPDATE message_parts SET charset='changed' WHERE id=?", arrayOf(third))
        assertThat(owner.remove(category, handles[0].id) { true }).isTrue()
        assertThat(owner.remove(category, handles[1].id) { true }).isTrue()
        assertThat(owner.remove(category, handles[2].id) { true }).isFalse()
        assertThat(dir.resolve(first.toString()).exists()).isFalse()
        assertThat(dir.resolve(second.toString()).exists()).isFalse()
        assertThat(dir.resolve(third.toString()).isFile).isTrue()
        assertThat(flags()).isEqualTo("X_DOWNLOADED_FULL")
        assertThat(db.readMessageParts().filter { it.id in listOf(first,second) }.map { it.serverExtra }).isEqualTo(listOf("2","3"))
        assertThat(db.readMessageParts().filter { it.id in listOf(first,second) }.all { it.dataLocation == 0 }).isTrue()
    }

    @Test fun protectsUnconfirmedRemappedDraftPendingLinkedAndInTransactionCopies() {
        val id = attachment("2")
        val path = dir.resolve(id.toString())
        val token = owner.item(row(id)).id
        assertThat(fixture.database.execute(true) { owner.remove(category, token) { true } }).isFalse()
        var calls = 0
        assertThat(owner.remove(category, token) { ++calls == 1 }).isFalse()
        db.execSQL("UPDATE folder_extra_values SET value_integer=13")
        assertThat(owner.remove(category, token) { true }).isFalse()
        db.execSQL("UPDATE folder_extra_values SET value_integer=NULL")
        assertThat(owner.item(row(id)).removable).isFalse()
        db.execSQL("UPDATE folder_extra_values SET value_integer=12")
        db.execSQL("INSERT INTO pending_commands(command,data) VALUES ('move','{}')")
        assertThat(owner.item(row(id)).removable).isFalse()
        db.execSQL("DELETE FROM pending_commands")
        db.execSQL("UPDATE messages SET flags='DRAFT,X_DOWNLOADED_FULL'")
        assertThat(owner.item(row(id)).removable).isFalse()
        db.execSQL("UPDATE messages SET flags='X_DOWNLOADED_FULL'")
        Files.createLink(dir.resolve("other").toPath(), path.toPath())
        assertThat(owner.item(row(id)).removable).isFalse()
        assertThat(path.isFile).isTrue()
    }

    @Test fun foreignFolderOrMessageCannotRetireReviewedCopy() {
        val id = attachment("3")
        val token = owner.item(row(id))
        assertThat(token.removable).isTrue()
        for (table in listOf("folders", "messages")) {
            db.execSQL("UPDATE $table SET account_id='different-synthetic-owner'")
            assertThat(owner.item(row(id)).removable).isFalse()
            assertThat(owner.remove(category, token.id) { true }).isFalse()
            assertThat(dir.resolve(id.toString()).isFile).isTrue()
            db.execSQL("UPDATE $table SET account_id=NULL")
        }
    }

    @Test fun offlineRemovalPreservesUnknownRepeatedAndUnicodeFlagsInOrder() {
        val body = db.createMessagePart(root = root.toInt(), mimeType = "text/plain", displayName = "noname.txt",
            dataLocation = 1, data = "synthetic".toByteArray())
        db.execSQL("UPDATE messages SET flags='CUSTOM,X_DOWNLOADED_FULL,CUSTOM,,旧,X_DOWNLOADED_PARTIAL,'")
        val token = owner.item(row(body))
        assertThat(owner.remove(StorageCategory.OFFLINE_MESSAGES, token.id) { true }).isTrue()
        assertThat(flags()).isEqualTo("CUSTOM,CUSTOM,旧")
    }

    @Test fun resumedCleanupLeavesRefetchedFileAndReplacedOwnerIntact() {
        val id = attachment("1")
        val identity = checkNotNull(row(id).identity)
        db.execSQL("CREATE TABLE storage_cache_retirements(part_id INTEGER PRIMARY KEY, identity TEXT NOT NULL)")
        db.execSQL("INSERT INTO storage_cache_retirements VALUES (?,?)", arrayOf<Any>(id,identity))
        val file = dir.resolve(id.toString())
        assertThat(file.delete()).isTrue()
        file.writeText("new remote download")
        owner.resumeRetirements()
        assertThat(file.readText()).isEqualTo("new remote download")
        assertThat(row(id).location).isEqualTo(2)
    }

    @Test fun resumedCleanupForgetsAReplacedUnownedFileWithoutUnlinkingIt() {
        val id = attachment("1")
        val identity = checkNotNull(row(id).identity)
        db.execSQL("CREATE TABLE storage_cache_retirements(part_id INTEGER PRIMARY KEY, identity TEXT NOT NULL)")
        db.execSQL("INSERT INTO storage_cache_retirements VALUES (?,?)", arrayOf<Any>(id, identity))
        db.execSQL("UPDATE message_parts SET data_location=0 WHERE id=?", arrayOf(id))
        val file = dir.resolve(id.toString())
        file.writeText("replacement with a different measured size")
        owner.resumeRetirements()
        assertThat(file.readText()).isEqualTo("replacement with a different measured size")
        assertThat(db.rawQuery("SELECT 1 FROM storage_cache_retirements", null).use { it.moveToFirst() }).isFalse()
    }

    @Test fun existingVersion92ReopensWithoutPayloadMigrationAndOldStyleWriterInvalidatesSelection() {
        val id = attachment("2")
        // Remove only the new extensions to reproduce a populated published v92 database.
        for (event in listOf("updated","inserted","deleted")) db.execSQL("DROP TRIGGER storage_part_review_$event")
        db.execSQL("DROP TABLE storage_part_reviews")
        db.execSQL("DROP INDEX storage_messages_root")
        assertThat(db.version).isEqualTo(92)
        val measured = mutableListOf<Long>()
        val readOnly = ManagedMailParts({ error("RPC must not open the writable owner") }, fixture.files) { account }
        kotlinx.coroutines.runBlocking { readOnly.visitReadOnly { measured += it.id } }
        assertThat(measured).isEqualTo(listOf(id))
        assertThat(db.rawQuery("SELECT 1 FROM sqlite_master WHERE name='storage_part_reviews'",null).use { it.moveToFirst() }).isFalse()
        val file = fixture.files.getDatabaseFile()
        android.database.sqlite.SQLiteDatabase.openDatabase(file.path, null, 0).use { reopened ->
            app.smallthings.email.legacy.storage.LegacyMailSchemaDefinitionFactory().createSchemaDefinition().initializeDatabase(reopened)
            assertThat(reopened.version).isEqualTo(92)
            assertThat(reopened.readMessages().single().id).isEqualTo(message)
        }
        fun tokenCount() = db.rawQuery("SELECT COUNT(*) FROM storage_part_reviews", null).use {
            check(it.moveToFirst()); it.getInt(0)
        }
        owner.visit { assertThat(it.bytes != null).isTrue() }
        assertThat(tokenCount()).isEqualTo(0)
        val selection = owner.item(row(id))
        assertThat(selection.removable).isTrue()
        assertThat(tokenCount()).isEqualTo(1)
        android.database.sqlite.SQLiteDatabase.openDatabase(file.path, null, 0).use { oldWriter ->
            oldWriter.execSQL("UPDATE message_parts SET encoding='base64' WHERE id=?",arrayOf(id))
        }
        assertThat(tokenCount()).isEqualTo(0)
        assertThat(owner.remove(category, selection.id) { true }).isFalse()
        assertThat(dir.resolve(id.toString()).isFile).isTrue()
    }

    @Test fun bodyRemovalFailureRollsBackInlinePayloadAndReaderFlags() {
        val body = db.createMessagePart(root = root.toInt(), mimeType = "text/plain", displayName = "noname.txt",
            dataLocation = 1, data = "body".toByteArray())
        val token = owner.item(row(body))
        assertThat(token.removable).isTrue()
        db.execSQL("CREATE TRIGGER storage_test_abort BEFORE UPDATE OF flags ON messages BEGIN SELECT RAISE(ABORT,'test'); END")
        assertFailure { owner.remove(StorageCategory.OFFLINE_MESSAGES, token.id) { true } }.isInstanceOf<RuntimeException>()
        assertThat(db.readMessageParts().single { it.id == body }.data!!.toString(Charsets.UTF_8)).isEqualTo("body")
        assertThat(flags()).isEqualTo("X_DOWNLOADED_FULL")
        db.execSQL("DROP TRIGGER storage_test_abort")
        assertThat(owner.remove(StorageCategory.OFFLINE_MESSAGES, token.id) { true }).isTrue()
        val attachment = owner.item(row(attachment("2")))
        assertThat(owner.remove(category, attachment.id) { true }).isTrue()
        assertThat(flags()).isEqualTo("")
    }
}
