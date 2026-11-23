package app.smallthings.email.legacy.preferences

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.smallthings.email.legacy.storage.fixture.sqliteFixtureTargetContext
import org.junit.runner.RunWith
import android.database.sqlite.SQLiteDatabaseCorruptException
import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import kotlin.test.assertFailsWith
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Test
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import app.smallthings.email.legacy.storage.fixture.SqliteFixtureContext

@RunWith(AndroidJUnit4::class)
class PreferencesDatabaseBootstrapTest {
    @get:Rule
    val directory = TemporaryFolder(sqliteFixtureTargetContext().cacheDir)

    private lateinit var context: Context
    private lateinit var persister: LegacyMailStoragePersister

    @Before
    fun setUpIsolatedDatabase() {
        context = SqliteFixtureContext(directory.root)
        persister = LegacyMailStoragePersister(context, TestLogger())
    }

    @Test
    fun freshDatabaseCreatesTheCurrentEmptySchemaDirectly() {
        assertThat(persister.loadValues().getAll()).isEmpty()

        context.openOrCreateDatabase(DATABASE_NAME, Context.MODE_PRIVATE, null).use { db ->
            assertThat(db.version).isEqualTo(32)
            db.rawQuery("PRAGMA table_info(preferences_storage)", null).use { cursor ->
                val columns = buildList {
                    while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("name")))
                }
                assertThat(columns).isEqualTo(listOf("primkey", "value"))
            }
        }
    }

    @Test
    fun currentDatabaseReopensWithoutRewritingAccountOrOAuthValues() {
        seedDatabase(version = 32)

        repeat(2) {
            assertThat(persister.loadValues().getAll()).isEqualTo(EXISTING_VALUES)
        }
        assertDatabaseUnchanged(version = 32)
    }

    @Test
    fun historicSchemaIsRejectedWithoutMigratingOrDeletingValues() {
        seedDatabase(version = 31)

        assertFailsWith<IllegalStateException> { persister.loadValues() }

        assertDatabaseUnchanged(version = 31)
    }

    @Test
    fun newerSchemaIsRejectedWithoutDowngradingOrDeletingValues() {
        seedDatabase(version = 33)

        assertFailsWith<IllegalStateException> { persister.loadValues() }

        assertDatabaseUnchanged(version = 33)
    }

    @Test
    fun unversionedExistingTableIsNotDroppedDuringInitialization() {
        seedDatabase(version = 0)

        assertFailsWith<IllegalStateException> { persister.loadValues() }

        assertDatabaseUnchanged(version = 0)
    }

    @Test
    fun unversionedUnrelatedTableIsPreservedWithoutAddingPreferencesSchema() {
        assertUnversionedTablePreserved("other_table")
    }

    @Test
    fun sqlitexTableIsNotMistakenForAReservedSqliteUnderscoreObject() {
        assertUnversionedTablePreserved("sqlitex")
    }

    @Test
    fun registeredCorruptionCallbackFailsWithoutDeletingTheDatabase() {
        seedDatabase(version = 32)
        var registeredHandler: DatabaseErrorHandler? = null
        val capturingContext = object : ContextWrapper(context) {
            override fun openOrCreateDatabase(
                name: String,
                mode: Int,
                factory: SQLiteDatabase.CursorFactory?,
                errorHandler: DatabaseErrorHandler?,
            ): SQLiteDatabase {
                registeredHandler = errorHandler
                return super.openOrCreateDatabase(name, mode, factory, errorHandler)
            }
        }
        LegacyMailStoragePersister(capturingContext, TestLogger()).loadValues()
        val handler = checkNotNull(registeredHandler)

        context.openOrCreateDatabase(DATABASE_NAME, Context.MODE_PRIVATE, null).use { db ->
            assertFailsWith<SQLiteDatabaseCorruptException> { handler.onCorruption(db) }
        }

        assertDatabaseUnchanged(version = 32)
    }

    private fun assertUnversionedTablePreserved(table: String) {
        context.openOrCreateDatabase(DATABASE_NAME, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE $table (value TEXT)")
            db.execSQL("INSERT INTO $table (value) VALUES (?)", arrayOf("synthetic-value"))
            db.version = 0
        }

        assertFailsWith<IllegalStateException> { persister.loadValues() }

        context.openOrCreateDatabase(DATABASE_NAME, Context.MODE_PRIVATE, null).use { db ->
            assertThat(db.version).isEqualTo(0)
            db.rawQuery("SELECT value FROM $table", null).use { cursor ->
                assertThat(cursor.count).isEqualTo(1)
                check(cursor.moveToFirst())
                assertThat(cursor.getString(0)).isEqualTo("synthetic-value")
            }
            db.rawQuery("SELECT name FROM sqlite_master WHERE name = 'preferences_storage'", null).use { cursor ->
                assertThat(cursor.count).isEqualTo(0)
            }
        }
    }

    private fun seedDatabase(version: Int) {
        context.openOrCreateDatabase(DATABASE_NAME, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL(
                "CREATE TABLE preferences_storage (primkey TEXT PRIMARY KEY ON CONFLICT REPLACE, value TEXT)",
            )
            EXISTING_VALUES.forEach { (key, value) ->
                db.execSQL("INSERT INTO preferences_storage (primkey, value) VALUES (?, ?)", arrayOf(key, value))
            }
            db.version = version
        }
    }

    private fun assertDatabaseUnchanged(version: Int) {
        context.openOrCreateDatabase(DATABASE_NAME, Context.MODE_PRIVATE, null).use { db ->
            assertThat(db.version).isEqualTo(version)
            db.rawQuery("SELECT primkey, value FROM preferences_storage", null).use { cursor ->
                val values = buildMap {
                    while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1))
                }
                assertThat(values).isEqualTo(EXISTING_VALUES)
            }
        }
    }

    companion object {
        private const val DATABASE_NAME = "preferences_storage"
        private val EXISTING_VALUES = mapOf(
            "accountUuids" to "synthetic-account",
            "synthetic-account.oAuthState" to "synthetic-authorization-state",
            "synthetic-account.clientIdPresetKey" to "thunderbird_desktop",
            "animations" to "false",
        )
    }
}
