package app.smallthings.email.legacy.mailstore

import android.database.sqlite.SQLiteDatabase
import app.smallthings.email.compat.legacy.message.extractors.PreviewResult.PreviewType
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderQueryRepository
import app.smallthings.email.feature.search.sql.LocalQuery
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.storage.LegacyMailRobolectricTest
import app.smallthings.email.legacy.storage.RobolectricTest
import app.smallthings.email.legacy.storage.messages.createDatabase
import app.smallthings.email.legacy.storage.messages.createFolder
import app.smallthings.email.legacy.storage.messages.createLockableDatabaseMock
import app.smallthings.email.legacy.storage.messages.createMessage
import assertk.all
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.prop
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.outcome.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class AutoExpandFolderBackendFoldersRefreshListenerTest {
    private val account = FakeLegacyAccount.create().copy(inboxFolderId = INBOX_FOLDER_ID)
    private val accountManager = FakeLegacyAccountManager(listOf(account))
    private val folderQueryRepository = FakeFolderQueryRepository(
        folderIdsByServerId = mapOf(IMPORTED_FOLDER_SERVER_ID to IMPORTED_FOLDER_ID),
        presentFolderIds = setOf(INBOX_FOLDER_ID, IMPORTED_FOLDER_ID, USER_FOLDER_ID),
    )

    private val testSubject = AutoExpandFolderBackendFoldersRefreshListener(
        accountManager = accountManager,
        accountId = account.id,
        folderQueryRepository = folderQueryRepository,
    )

    @Test
    fun `refresh should apply the imported auto-expand folder and clear it`() = runTest {
        // Arrange
        accountManager.replace(account.copy(importedAutoExpandFolder = IMPORTED_FOLDER_SERVER_ID))

        // Act
        refreshFolderList()

        // Assert
        assertThat(accountManager.findById(account.id)).isNotNull().all {
            prop(LegacyAccount::autoExpandFolderId).isEqualTo(IMPORTED_FOLDER_ID)
            prop(LegacyAccount::importedAutoExpandFolder).isNull()
        }
    }

    @Test
    fun `later refresh should keep the auto-expand folder chosen after the import`() = runTest {
        // Arrange
        accountManager.replace(account.copy(importedAutoExpandFolder = IMPORTED_FOLDER_SERVER_ID))
        refreshFolderList()
        accountManager.updateSync(account.id) { it.copy(autoExpandFolderId = USER_FOLDER_ID) }

        // Act
        refreshFolderList()

        // Assert
        assertThat(accountManager.findById(account.id)).isNotNull()
            .prop(LegacyAccount::autoExpandFolderId).isEqualTo(USER_FOLDER_ID)
    }

    @Test
    fun `refresh should keep account changes made while folders are queried`() = runTest {
        // Arrange
        accountManager.replace(account.copy(importedAutoExpandFolder = IMPORTED_FOLDER_SERVER_ID))
        folderQueryRepository.onQuery = {
            // Simulates another component saving the account, e.g. a refreshed OAuth state
            accountManager.updateSync(account.id) { it.copy(oAuthState = "refreshed") }
        }

        // Act
        refreshFolderList()

        // Assert
        assertThat(accountManager.findById(account.id)).isNotNull().all {
            prop(LegacyAccount::oAuthState).isEqualTo("refreshed")
            prop(LegacyAccount::autoExpandFolderId).isEqualTo(IMPORTED_FOLDER_ID)
        }
    }

    @Test
    fun `refresh should keep the auto-expand folder chosen during an imported folder lookup`() = runTest {
        accountManager.replace(account.copy(importedAutoExpandFolder = IMPORTED_FOLDER_SERVER_ID))
        folderQueryRepository.onQuery = {
            accountManager.updateSync(account.id) {
                it.copy(autoExpandFolderId = USER_FOLDER_ID, importedAutoExpandFolder = null)
            }
        }

        refreshFolderList()

        assertThat(accountManager.findById(account.id)).isNotNull().all {
            prop(LegacyAccount::autoExpandFolderId).isEqualTo(USER_FOLDER_ID)
            prop(LegacyAccount::importedAutoExpandFolder).isNull()
        }
    }

    @Test
    fun `first refresh should keep None chosen after the refresh starts`() = runTest {
        accountManager.replace(account.copy(inboxFolderId = null, importedAutoExpandFolder = IMPORTED_FOLDER_SERVER_ID))
        val finish = testSubject.onBeforeFolderListRefresh()
        accountManager.updateSync(account.id) {
            it.copy(autoExpandFolderId = null, importedAutoExpandFolder = null)
        }
        // Special folders are applied before the auto-select listener runs.
        accountManager.updateSync(account.id) { it.copy(inboxFolderId = INBOX_FOLDER_ID) }

        finish()

        assertThat(accountManager.findById(account.id)).isNotNull().all {
            prop(LegacyAccount::inboxFolderId).isEqualTo(INBOX_FOLDER_ID)
            prop(LegacyAccount::autoExpandFolderId).isNull()
            prop(LegacyAccount::importedAutoExpandFolder).isNull()
        }
    }

    @Test
    fun `overlapping refreshes retain the first-sync state of their own updater`() = runTest {
        accountManager.replace(account.copy(inboxFolderId = null, autoExpandFolderId = null))
        val first = testSubject.onBeforeFolderListRefresh()
        accountManager.updateSync(account.id) { it.copy(inboxFolderId = INBOX_FOLDER_ID) }
        val second = testSubject.onBeforeFolderListRefresh()
        first()
        second()
        assertThat(accountManager.findById(account.id)?.autoExpandFolderId).isEqualTo(INBOX_FOLDER_ID)
    }

    @Test
    fun `empty or missing import wins over first sync inbox and a present local selection`() = runTest {
        for (imported in listOf("", "missing")) {
            accountManager.replace(account.copy(
                inboxFolderId = null, autoExpandFolderId = USER_FOLDER_ID, importedAutoExpandFolder = imported,
            ))
            val finish = testSubject.onBeforeFolderListRefresh()
            accountManager.updateSync(account.id) { it.copy(inboxFolderId = INBOX_FOLDER_ID) }
            finish()
            assertThat(accountManager.findById(account.id)).isNotNull().all {
                prop(LegacyAccount::autoExpandFolderId).isNull()
                prop(LegacyAccount::importedAutoExpandFolder).isNull()
            }
        }
    }

    @Test
    fun `a lookup finishing after account replacement cannot consume its identical import`() = runTest {
        val original = account.copy(importedAutoExpandFolder = IMPORTED_FOLDER_SERVER_ID)
        accountManager.replace(original)
        val replacement = original.copy(name = "replacement")
        folderQueryRepository.onQuery = {
            accountManager.remove(account.id)
            accountManager.replace(replacement)
        }
        refreshFolderList()
        assertThat(accountManager.findById(account.id)).isEqualTo(replacement)
    }

    private suspend fun refreshFolderList() {
        testSubject.onBeforeFolderListRefresh().invoke()
    }

    private class FakeFolderQueryRepository(
        private val folderIdsByServerId: Map<String, Long>,
        private val presentFolderIds: Set<Long>,
    ) : FolderQueryRepository {
        var onQuery: () -> Unit = {}

        override suspend fun findById(accountId: AccountId, folderId: Long): Outcome<Folder?, FolderError> =
            error("Not used in this test")

        override suspend fun findFolderServerIdById(
            accountId: AccountId,
            folderId: Long,
        ): Outcome<FolderServerId?, FolderError> = error("Not used in this test")

        override suspend fun findIdByServerId(
            accountId: AccountId,
            folderServerId: FolderServerId,
        ): Outcome<Long?, FolderError> {
            onQuery()
            return Outcome.success(folderIdsByServerId[folderServerId.serverId])
        }

        override suspend fun isPresent(accountId: AccountId, folderId: Long): Boolean {
            onQuery()
            return folderId in presentFolderIds
        }
    }

    private companion object {
        const val INBOX_FOLDER_ID = 1L
        const val IMPORTED_FOLDER_ID = 2L
        const val USER_FOLDER_ID = 3L
        const val IMPORTED_FOLDER_SERVER_ID = "Imported"
    }
}

/** Private in-memory database only; no account, transport, or send surface. */
class ComposeActionStoreTest : RobolectricTest() {
    @Test
    fun sameSourceReceiptWinsButPendingAndCompletedConflictsDoNotInsert() = withStore { db, store ->
        val draft = Long.MIN_VALUE + 3
        val part = Long.MAX_VALUE - 9
        seedDraft(db, draft, part, 10L)
        store.recordDraft(draft, "initial")
        val record = store.prepare("one", "first", draft, "initial", 10L)
        assertTrue(record.prepared)
        assertEquals(record, store.prepare("one", "first", draft, null, null))
        expectFailure<IllegalStateException>("Check failed.") {
            store.prepare("one", "other", draft, "initial", 10L)
        }
        expectFailure<ComposeSourceBusy>("Another send attempt owns this draft or composer") {
            store.prepare("other", "other", draft, "initial", 10L)
        }
        assertNull(store.find("other"))
        store.acknowledge("one", Long.MAX_VALUE)
        assertEquals(10L to "fixture", store.unchangedDraft("one"))
        store.recordDraft(draft, "edited")
        assertNull(store.unchangedDraft("one"))
        assertTrue(store.finish("one"))
        assertEquals("one", store.acknowledged(draft, "other")?.id)
        expectFailure<ComposeSourceBusy>("Another send attempt owns this draft or composer") {
            store.prepare("other", "other", draft, "edited", 10L)
        }
        assertTrue(store.release("one"))
        assertNull(store.acknowledged(draft, "other"))
        assertEquals("other", store.prepare("other", "other", draft, "edited", 10L).id)
    }

    @Test
    fun proofFailureAndOuterRollbackCannotCreateAReservation() = withStore { db, store ->
        seedDraft(db, 0L, 0L, 0L)
        expectFailure<IllegalStateException>("Draft revision is unavailable") {
            store.prepare("bad-folder", "draft owner", 0L, "fixture", 1L)
        }
        assertNull(store.find("bad-folder"))
        db.beginTransaction()
        try {
            assertEquals(0L, checkNotNull(store.prepare("rolled-back", "draft owner", 0L, "fixture", 0L).draftId))
        } finally {
            db.endTransaction()
        }
        assertNull(store.find("rolled-back"))
        assertNull(store.prepare("blank", "draft owner", null, null, null).draftId)
        assertFalse(store.retire("blank", "wrong editor"))
        assertTrue(store.retire("blank", "draft owner"))
    }

    @Test
    fun unrelatedOrphanReentryStillChecksLiveOwnershipLazily() {
        var reads = 0
        val row = ComposeAction("orphan", "old editor", null, "prepared")
        assertTrue(row.reentry(null, "old editor", null) { reads++; true })
        assertEquals(0, reads)
        assertFalse(row.reentry(null, "new editor", null) { reads++; true })
        assertEquals(1, reads)
        assertTrue(row.reentry(null, "new editor", null) { reads++; false })
        assertEquals(2, reads)
        assertFalse(row.copy(draftId = Long.MIN_VALUE).reentry(null, "new editor", null) { reads++; false })
        assertEquals(2, reads)
    }

    private inline fun <reified E : Exception> expectFailure(message: String, block: () -> Unit) {
        try {
            block()
            fail("Expected ${E::class.java.simpleName}")
        } catch (e: Exception) {
            assertEquals(E::class.java, e.javaClass)
            assertEquals(message, e.message)
        }
    }

    private fun seedDraft(db: SQLiteDatabase, draft: Long, part: Long, folder: Long) {
        db.execSQL("INSERT INTO messages VALUES (?, ?, ?, 'fixture', 0, 0)", arrayOf(draft, part, folder))
    }

    private fun withStore(test: (SQLiteDatabase, ComposeActionStore) -> Unit) {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE compose_actions(action_id TEXT PRIMARY KEY, session_id TEXT NOT NULL, " +
                "draft_id INTEGER, draft_part INTEGER, draft_folder INTEGER, draft_revision TEXT, " +
                "state TEXT NOT NULL, queued_message_id INTEGER)")
            db.execSQL("CREATE TABLE compose_draft_revision(draft_id INTEGER PRIMARY KEY, root INTEGER NOT NULL, revision TEXT NOT NULL)")
            db.execSQL("CREATE TABLE messages(id INTEGER PRIMARY KEY, message_part_id INTEGER, folder_id INTEGER, " +
                "uid TEXT, empty INTEGER, deleted INTEGER)")
            test(db, ComposeActionStore(db))
        }
    }
}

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
