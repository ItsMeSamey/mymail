package app.smallthings.email.legacy.mailstore

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import app.smallthings.email.core.android.testing.RobolectricTest
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode

@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class LockableDatabaseOpenFailureTest : RobolectricTest() {
    @get:Rule
    val directory = TemporaryFolder()

    @Test
    fun failedOpenDoesNotDeleteDatabaseOrRetryContextOpen() {
        val file = directory.newFile("mail.db")
        val original = "unavailable database bytes".toByteArray().also(file::writeBytes)
        val context = mock<Context>()
        val failure = SQLiteException("unavailable")
        doThrow(failure).whenever(context).openOrCreateDatabase(
            eq(file.name), eq(Context.MODE_PRIVATE), isNull<SQLiteDatabase.CursorFactory>(), any<DatabaseErrorHandler>(),
        )
        val database = database(context, file)

        assertSame(failure, assertThrows(SQLiteException::class.java) { database.open() })

        assertArrayEquals(original, file.readBytes())
        verify(context, times(1)).openOrCreateDatabase(
            eq(file.name), eq(Context.MODE_PRIVATE), isNull<SQLiteDatabase.CursorFactory>(), any<DatabaseErrorHandler>(),
        )
    }

    @Test
    fun corruptionCallbackDoesNotDeleteOriginalFile() {
        val file = directory.newFile("mail.db")
        val original = "retain recoverable bytes".toByteArray().also(file::writeBytes)
        val context = mock<Context>()
        val failure = SQLiteException("corrupt")
        doAnswer { invocation ->
            invocation.getArgument<DatabaseErrorHandler>(3).onCorruption(mock())
            throw failure
        }.whenever(context).openOrCreateDatabase(
            eq(file.name), eq(Context.MODE_PRIVATE), isNull<SQLiteDatabase.CursorFactory>(), any<DatabaseErrorHandler>(),
        )

        assertSame(failure, assertThrows(SQLiteException::class.java) { database(context, file).open() })

        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun schemaFailureClosesTheOpenedHandleAndPreservesOriginalFile() {
        val file = directory.newFile("mail.db")
        val original = "existing mail".toByteArray().also(file::writeBytes)
        val handle = mock<SQLiteDatabase>()
        whenever(handle.version).thenReturn(61)
        val context = mock<Context>()
        whenever(context.openOrCreateDatabase(
            eq(file.name), eq(Context.MODE_PRIVATE), isNull<SQLiteDatabase.CursorFactory>(), any<DatabaseErrorHandler>(),
        )).thenReturn(handle)
        val schema = mock<LockableDatabase.SchemaDefinition>()
        whenever(schema.version).thenReturn(92)
        val failure = SQLiteException("unsupported schema")
        doThrow(failure).whenever(schema).initializeDatabase(handle)

        assertSame(failure, assertThrows(SQLiteException::class.java) { database(context, file, schema).open() })

        verify(handle).close()
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun clashingDatabaseParentFileIsPreserved() {
        val parent = directory.newFile("blocked")
        val original = "existing file".toByteArray().also(parent::writeBytes)
        val files = mock<StorageFilesProvider>()
        whenever(files.getDatabaseFile()).thenReturn(File(parent, "mail.db"))
        val context = mock<Context>()
        val database = LockableDatabase(context, files, mock(), mock())

        assertThrows(IllegalStateException::class.java) { database.open() }

        assertArrayEquals(original, parent.readBytes())
        org.mockito.kotlin.verifyNoInteractions(context)
    }

    private fun database(
        context: Context,
        file: File,
        schema: LockableDatabase.SchemaDefinition = mock(),
    ): LockableDatabase =
        object : LockableDatabase(context, mock(), schema, mock()) {
            override fun prepareStorage(): File = file
        }
}
