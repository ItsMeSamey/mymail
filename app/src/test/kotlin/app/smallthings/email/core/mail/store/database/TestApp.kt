package app.smallthings.email.legacy.storage

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import app.smallthings.email.compat.core.android.common.provider.NotificationIconResourceProvider
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.logging.DebugLogConfigurator
import app.smallthings.email.core.preference.storage.StoragePersister
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider
import app.smallthings.email.legacy.AppConfig
import app.smallthings.email.legacy.Core
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.DefaultAppConfig
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.crypto.EncryptionExtractor
import app.smallthings.email.legacy.legacyCoreModule
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.preferences.LegacyMailStoragePersister
import app.smallthings.email.legacy.storage.messages.FakeLocalMessageUidPrefixProvider
import net.thunderbird.components.core.logging.LogLevel
import net.thunderbird.components.core.logging.LogLevelProvider
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.logging.LoggingControl
import net.thunderbird.components.core.logging.testing.TestLogger
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.test.AutoCloseKoinTest
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode

class TestApp : Application() {
    override fun onCreate() {
        Core.earlyInit()

        super.onCreate()

        Log.logger = logger
        DI.start(
            application = this,
            modules = legacyCoreModule + storageModule + testModule,
        )

        LegacyMail.init()
        Core.init(this)
    }

    companion object {
        val logger: Logger = TestLogger()
    }
}

val testModule = module {
    single<Logger> { TestApp.logger }
    single<LogLevelProvider> { LogLevelProvider { LogLevel.DEBUG } }
    single<Logger>(named("syncDebug")) { TestApp.logger }
    single<DebugLogConfigurator> { mock() }
    single<LoggingControl> { mock() }
    single<AppConfig> { DefaultAppConfig(emptyList()) }
    single { mock<CoreResourceProvider>() }
    single { mock<EncryptionExtractor>() }
    single<StoragePersister> { LegacyMailStoragePersister(get(), get()) }
    single { mock<BackendManager>() }
    single<AccountDefaultsProvider> { mock<AccountDefaultsProvider>() }
    single<LegacyAccountManager> { mock() }
    single<NotificationIconResourceProvider> {
        object : NotificationIconResourceProvider {
            override val pushNotificationIcon: Int = 0
        }
    }
    single<PlatformConfigProvider> { FakePlatformConfigProvider() }
    single<LocalMessageUidPrefixProvider> { FakeLocalMessageUidPrefixProvider() }
}

class FakePlatformConfigProvider : PlatformConfigProvider {
    override val isDebug: Boolean
        get() = true
}

/**
 * A Robolectric test that creates an instance of our [Application] test class [TestApp].
 *
 * See also [RobolectricTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApp::class)
abstract class LegacyMailRobolectricTest : AutoCloseKoinTest()

@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class StoreSchemaDefinitionTest : RobolectricTest() {
    private val schema = StoreSchemaDefinition()

    @get:Rule
    val directory = TemporaryFolder()

    @Test
    fun freshMailStoreMatchesThePreviousCurrentSchema() {
        SQLiteDatabase.create(null).use { expected ->
            val fixture = javaClass.getResourceAsStream("/mail-schema-v92.json")!!.bufferedReader().use { it.readText() }
            val statements = JSONArray(fixture)
            for (index in 0 until statements.length()) expected.execSQL(statements.getString(index))
            SQLiteDatabase.create(null).use { actual ->
                schema.initializeDatabase(actual)

                assertEquals(92, actual.version)
                val previous = schemaObjects(expected)
                val (original, added) = schemaObjects(actual).partition { it in previous }
                assertEquals(previous, original)
                val extensionIds = added.map { it.split('|', limit = 3).let { (type, name) -> "$type|$name" } }
                assertEquals(setOf(
                    "table|storage_part_reviews", "index|storage_messages_root", "trigger|storage_part_review_updated",
                    "trigger|storage_part_review_inserted", "trigger|storage_part_review_deleted",
                    "table|outbox_submission", "table|compose_actions", "table|compose_draft_revision",
                    "index|compose_active_draft", "index|compose_active_session", "index|compose_draft_root",
                    "index|compose_recovery_draft", "index|compose_recovery_session",
                    "trigger|compose_draft_changed", "trigger|compose_draft_removed", "trigger|compose_mime_added",
                    "trigger|compose_mime_changed", "trigger|compose_mime_removed", "trigger|compose_source_removed",
                    "trigger|compose_source_revised", "table|folder_setting_revisions", "trigger|folder_setting_created",
                    "trigger|folder_setting_changed", "trigger|folder_setting_deleted",
                    "index|message_parts_child_parent", "table|reader_body_revisions", "trigger|reader_body_part_inserted",
                    "trigger|reader_body_part_updated", "trigger|reader_body_part_deleted",
                ), extensionIds.toSet())
            }
        }
    }

    @Test
    fun failedExtensionInstallRollsBackEarlierStatementsWithoutTouchingMail() {
        freshDatabase().use { db ->
            db.execSQL("INSERT INTO folders(id,name) VALUES (1,'Synthetic')")
            db.execSQL("DELETE FROM folder_setting_revisions WHERE folder_id=1")
            db.execSQL("DROP INDEX compose_recovery_session")
            db.execSQL("CREATE TRIGGER reject_backfill BEFORE INSERT ON folder_setting_revisions " +
                "BEGIN SELECT RAISE(ABORT,'synthetic'); END")
            val before = schemaObjects(db)
            assertThrows(SQLiteException::class.java) { schema.ensureCurrentExtensions(db) }
            assertEquals(before, schemaObjects(db))
            assertEquals(92, db.version)
            assertEquals("Synthetic", text(db, "SELECT name FROM folders WHERE id=1"))
            db.execSQL("DROP TRIGGER reject_backfill")
            schema.ensureCurrentExtensions(db)
            assertEquals(1L, number(db, "SELECT count(*) FROM folder_setting_revisions WHERE folder_id=1"))
        }
    }

    @Test
    fun reopeningPopulatedHistoricStoreLeavesReaderIndexForCompaction() {
        freshDatabase().use { db ->
            val indexCount = "SELECT count(*) FROM sqlite_master WHERE type='index' AND name='message_parts_child_parent'"
            db.execSQL("DROP INDEX message_parts_child_parent")
            db.execSQL("INSERT INTO message_parts(type, parent, seq, data_location) VALUES (0, -1, 0, 0)")
            schema.initializeDatabase(db)
            assertEquals(0L, number(db, indexCount))
            db.execSQL("DELETE FROM message_parts")
            schema.initializeDatabase(db)
            assertEquals(1L, number(db, indexCount))
        }
    }

    @Test
    fun readerBodyRevisionTracksInlineWritesAndRootReuseAcrossTransactions() {
        freshDatabase().use { database ->
            database.execSQL("DROP TRIGGER reader_body_part_inserted")
            database.execSQL("DROP TRIGGER reader_body_part_updated")
            database.execSQL("DROP TRIGGER reader_body_part_deleted")
            database.execSQL("DROP TABLE reader_body_revisions")
            database.execSQL("INSERT INTO message_parts (id, type, parent, seq, data_location) " +
                "VALUES (8, 0, -1, 0, 0), (9, 0, -1, 0, 0)")
            database.execSQL("INSERT INTO messages (id, message_part_id) VALUES (4, 9)")
            schema.initializeDatabase(database)

            fun stamp(): String? = database.rawQuery(
                "SELECT hex(r.revision), r.revision IS NULL FROM messages m " +
                    "JOIN message_parts p ON p.id = m.message_part_id " +
                    "LEFT JOIN reader_body_revisions r ON r.root = p.id WHERE m.id = 4",
                null,
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                if (cursor.getInt(1) == 1) null else cursor.getString(0)
            }

            val replace = {
                database.execSQL("DELETE FROM message_parts WHERE root = 9")
                database.execSQL("INSERT INTO message_parts (type, parent, seq, data_location, data) " +
                    "VALUES (0, -1, 0, 0, X'42')")
            }
            assertNull(stamp())
            database.beginTransaction()
            try {
                replace()
                assertTrue(stamp()?.matches(Regex("[0-9A-F]{32}")) == true)
            } finally {
                database.endTransaction()
            }
            assertNull(stamp())
            replace()
            val replacement = stamp()
            assertTrue(replacement?.matches(Regex("[0-9A-F]{32}")) == true)
            database.execSQL("UPDATE messages SET read = 1 WHERE id = 4")
            assertEquals(replacement, stamp())

            database.execSQL("INSERT INTO message_parts (id, type, root, parent, seq, data_location) " +
                "VALUES (3, 0, 9, 9, 1, 0), (10, 0, 9, 9, 2, 0)")
            val withChildren = stamp()
            assertNotEquals(replacement, withChildren)
            database.execSQL("UPDATE message_parts SET data = X'43' WHERE id = 10")
            assertNotEquals(withChildren, stamp())
            database.execSQL("DELETE FROM messages WHERE id = 4")
            assertEquals(0L, number(database, "SELECT count(*) FROM reader_body_revisions"))
        }
    }

    @Test
    fun composeExtensionsRejectDuplicateActiveDraftsAndInvalidateChangedDraftRevisions() {
        freshDatabase().use { database ->
            database.execSQL("INSERT INTO messages (id, new_message) VALUES (17, 1)")
            database.execSQL("INSERT INTO compose_draft_revision (draft_id, root, revision) VALUES (17, 7, 'old')")
            val insert = "INSERT INTO compose_actions (action_id, session_id, draft_id, state) VALUES (?, ?, 17, 'prepared')"
            database.execSQL(insert, arrayOf("action-one", "session-one"))
            assertThrows(SQLiteException::class.java) {
                database.execSQL(insert, arrayOf("action-two", "session-two"))
            }
            database.execSQL("UPDATE messages SET deleted = 1 WHERE id = 17")
            assertEquals(0L, number(database, "SELECT count(*) FROM compose_draft_revision WHERE draft_id = 17"))
            assertEquals(1L, number(database, "SELECT count(*) FROM compose_actions WHERE draft_id = 17"))
        }
    }

    @Test
    fun openingAnExistingStoreAssignsEachFolderOneStableRevision() {
        SQLiteDatabase.create(null).use { database ->
            schema.initializeDatabase(database)
            database.execSQL("INSERT INTO folders (id, name) VALUES (9, 'synthetic existing folder')")
            database.execSQL("DROP TRIGGER folder_setting_created")
            database.execSQL("DROP TRIGGER folder_setting_changed")
            database.execSQL("DROP TRIGGER folder_setting_deleted")
            database.execSQL("DROP TABLE folder_setting_revisions")
            schema.initializeDatabase(database)
            val query = "SELECT revision FROM folder_setting_revisions WHERE folder_id=9"
            val first = text(database, query)
            assertTrue(first.matches(Regex("[0-9a-f]{64}")))
            schema.initializeDatabase(database)
            assertEquals(first, text(database, query))
        }
    }

    @Test
    fun currentOnDiskDatabaseRetainsDraftAndPendingSendAcrossReopen() {
        val file = directory.newFile("current.db")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
            schema.initializeDatabase(database)
            database.execSQL("DROP TABLE outbox_submission")
            database.execSQL("INSERT INTO messages (id, subject, new_message) VALUES (1, 'Unsent draft', 1)")
            database.execSQL("INSERT INTO pending_commands (id, command, data) VALUES (1, 'append', 'pending-data')")
            database.execSQL("INSERT INTO outbox_state (message_id, send_state, number_of_send_attempts) VALUES (1, 'queued', 2)")
        }

        SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
            val before = schemaObjects(database)
            schema.initializeDatabase(database)

            assertEquals(92, database.version)
            assertEquals(before, schemaObjects(database).filterNot { it.startsWith("table|outbox_submission|") })
            assertEquals(1, schemaObjects(database).count { it.startsWith("table|outbox_submission|") })
            schema.initializeDatabase(database)
            assertEquals(1, schemaObjects(database).count { it.startsWith("table|outbox_submission|") })
            assertEquals("Unsent draft", text(database, "SELECT subject FROM messages WHERE id = 1"))
            assertEquals("pending-data", text(database, "SELECT data FROM pending_commands WHERE id = 1"))
            assertEquals("queued", text(database, "SELECT send_state FROM outbox_state WHERE message_id = 1"))
            assertEquals(2L, number(database, "SELECT number_of_send_attempts FROM outbox_state WHERE message_id = 1"))
        }
    }

    @Test
    fun historicAndNewerSchemasAreRejectedWithoutModifyingData() {
        for (version in listOf(1, 61, 91, 93)) {
            SQLiteDatabase.create(null).use { database ->
                database.execSQL("CREATE TABLE messages (subject TEXT)")
                database.execSQL("INSERT INTO messages VALUES ('Keep this draft')")
                database.version = version
                val before = schemaObjects(database)

                assertThrows(SQLiteException::class.java) { schema.initializeDatabase(database) }

                assertEquals(version, database.version)
                assertEquals(before, schemaObjects(database))
                assertEquals("Keep this draft", text(database, "SELECT subject FROM messages"))
            }
        }
    }

    @Test
    fun nonemptyUnversionedDatabaseIsRejectedWithoutRecreatingTables() {
        for (table in listOf("messages", "sqlitex")) {
            SQLiteDatabase.create(null).use { database ->
                database.execSQL("CREATE TABLE $table (subject TEXT)")
                database.execSQL("INSERT INTO $table VALUES ('Keep this draft')")
                val before = schemaObjects(database)

                assertThrows(SQLiteException::class.java) { schema.initializeDatabase(database) }

                assertEquals(0, database.version)
                assertEquals(before, schemaObjects(database))
                assertEquals("Keep this draft", text(database, "SELECT subject FROM $table"))
            }
        }
    }

    @Test
    fun androidMetadataAlonePermitsFreshMailDatabase() {
        SQLiteDatabase.create(null).use { database ->
            database.execSQL("CREATE TABLE IF NOT EXISTS android_metadata (locale TEXT)")
            database.execSQL("DELETE FROM android_metadata")
            database.execSQL("INSERT INTO android_metadata VALUES ('en_AU')")

            schema.initializeDatabase(database)

            assertEquals(92, database.version)
            assertEquals("en_AU", text(database, "SELECT locale FROM android_metadata"))
            assertEquals(0L, number(database, "SELECT count(*) FROM messages"))
        }
    }

    @Test
    fun markingNewMessageReadClearsNewFlag() {
        freshDatabase().use { database ->
            database.execSQL("INSERT INTO messages (id, new_message, read) VALUES (1, 1, 0)")

            database.execSQL("UPDATE messages SET read = 1 WHERE id = 1")

            assertEquals(0L, number(database, "SELECT new_message FROM messages WHERE id = 1"))
        }
    }

    @Test
    fun folderDeletionRemovesRelatedMessageContentAndQueueState() {
        freshDatabase().use { database ->
            database.execSQL("PRAGMA foreign_keys = ON")
            database.execSQL("INSERT INTO folders (id, name) VALUES (1, 'Drafts')")
            database.execSQL("INSERT INTO folder_extra_values (folder_id, name, value_text) VALUES (1, 'test', 'value')")
            database.execSQL("INSERT INTO message_parts (id, type, parent, seq, data_location) VALUES (10, 0, -1, 0, 0)")
            database.execSQL("INSERT INTO messages (id, folder_id, message_part_id) VALUES (20, 1, 10)")
            database.execSQL("INSERT INTO threads (id, message_id) VALUES (30, 20)")
            database.execSQL("INSERT INTO messages_fulltext (docid, fulltext) VALUES (20, 'body')")
            database.execSQL("INSERT INTO outbox_state (message_id, send_state) VALUES (20, 'queued')")
            database.execSQL("INSERT INTO notifications (message_id, notification_id, timestamp) VALUES (20, 1, 123)")

            database.execSQL("DELETE FROM folders WHERE id = 1")

            for (table in listOf("messages", "message_parts", "threads", "messages_fulltext", "folder_extra_values", "outbox_state", "notifications")) {
                assertEquals(table, 0L, number(database, "SELECT count(*) FROM $table"))
            }
        }
    }

    private fun freshDatabase(): SQLiteDatabase =
        SQLiteDatabase.create(null).also(schema::initializeDatabase)

    private fun schemaObjects(database: SQLiteDatabase): List<String> =
        database.rawQuery("SELECT type, name, sql FROM sqlite_master WHERE sql IS NOT NULL ORDER BY type, name", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(listOf(cursor.getString(0), cursor.getString(1), cursor.getString(2)).joinToString("|"))
            }
        }

    private fun text(database: SQLiteDatabase, sql: String): String =
        database.rawQuery(sql, null).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getString(0)
        }

    private fun number(database: SQLiteDatabase, sql: String): Long =
        database.rawQuery(sql, null).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getLong(0)
        }
}
