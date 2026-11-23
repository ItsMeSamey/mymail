package app.smallthings.email.legacy.storage.fixture

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

private const val SQLITE_TEST_APPLICATION_ID = "app.smallthings.email.sqlite.tests"

/** Refuse all data access unless both instrumentation contexts belong to this synthetic-only APK. */
internal fun sqliteFixtureTargetContext(): Context {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    check(instrumentation.context.packageName == SQLITE_TEST_APPLICATION_ID)
    return instrumentation.targetContext.also {
        check(it.packageName == SQLITE_TEST_APPLICATION_ID)
    }
}

/** Real Android SQLite, with every database confined to one test's private temporary directory. */
internal class SqliteFixtureContext(directory: File) : ContextWrapper(sqliteFixtureTargetContext()) {
    private val databaseDirectory = directory.canonicalFile.also {
        check(it.isDirectory)
        check(it.path.startsWith(cacheDir.canonicalPath + File.separator))
    }

    override fun getApplicationContext(): Context = this

    override fun getDatabasePath(name: String): File {
        require(name.isNotBlank() && name != "." && name != ".." && '/' !in name && '\\' !in name)
        return File(databaseDirectory, name).also {
            check(it.canonicalFile.parentFile == databaseDirectory)
        }
    }

    override fun openOrCreateDatabase(
        name: String,
        mode: Int,
        factory: SQLiteDatabase.CursorFactory?,
    ): SQLiteDatabase = openOrCreateDatabase(name, mode, factory, null)

    override fun openOrCreateDatabase(
        name: String,
        mode: Int,
        factory: SQLiteDatabase.CursorFactory?,
        errorHandler: DatabaseErrorHandler?,
    ): SQLiteDatabase {
        require(mode == Context.MODE_PRIVATE)
        return SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, errorHandler)
    }
}
