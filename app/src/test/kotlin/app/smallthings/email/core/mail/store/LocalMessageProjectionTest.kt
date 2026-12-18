package app.smallthings.email.legacy.mailstore

import app.smallthings.email.compat.legacy.message.extractors.PreviewResult.PreviewType
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.search.sql.LocalQuery
import app.smallthings.email.legacy.storage.LegacyMailRobolectricTest
import app.smallthings.email.legacy.storage.messages.createDatabase
import app.smallthings.email.legacy.storage.messages.createFolder
import app.smallthings.email.legacy.storage.messages.createLockableDatabaseMock
import app.smallthings.email.legacy.storage.messages.createMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class LocalMessageProjectionTest : LegacyMailRobolectricTest() {
    @Test
    fun envelopeUsesFullWidthFolderIdAndKeepsDedicatedColumnsAuthoritative() {
        createDatabase().use { db ->
            val originalFolder = db.createFolder(name = "wide")
            val wide = (1L shl 32) + originalFolder
            db.execSQL("UPDATE folders SET id=? WHERE id=?", arrayOf(wide, originalFolder))
            val id = db.createMessage(
                folderId = wide, uid = "a", flags = "SEEN,FLAGGED,DELETED,ANSWERED,X_DOWNLOADED_FULL,UNKNOWN,DRAFT",
                previewType = PreviewType.TEXT, preview = "body", mimeType = "TEXT/HTML", forwarded = true,
            )
            db.execSQL("UPDATE messages SET subject=NULL,answered=4294967297 WHERE id=?", arrayOf(id))
            val store = mock<LocalStore>()
            whenever(store.database).thenReturn(createLockableDatabaseMock(db))
            val local = LocalMessage(store, "a", null, mock(), mock())
            val sql = LocalStore.envelopeSql(LocalQuery.ALL_ROWS, 0)
            db.rawQuery(sql, arrayOf(wide.toString())).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(26, cursor.columnCount)
                local.populateFromGetMessageCursor(cursor)
            }
            assertEquals(wide, local.folder.databaseId)
            assertEquals(id, local.databaseId)
            assertEquals(-1L, local.threadId)
            assertEquals(-1L, local.rootId)
            assertEquals("", local.subject)
            assertEquals("text/html", local.mimeType)
            assertEquals("body", local.preview)
            assertEquals(setOf(Flag.ANSWERED, Flag.FORWARDED, Flag.X_DOWNLOADED_FULL, Flag.DRAFT), local.flags)
        }
    }
}
