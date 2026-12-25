package app.smallthings.email.legacy.backend.pop3

import app.smallthings.email.compat.backend.testing.InMemoryBackendStorage
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.backend.api.BackendFolderUpdater
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.mail.store.pop3.Pop3Folder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CommandRefreshFolderListTest {
    @Test
    fun `a committed inbox survives failed close and retries publication without another create`() {
        val rows = InMemoryBackendStorage()
        var attempts = 0
        val backend = object : BackendStorage by rows {
            override fun createFolderUpdater(): BackendFolderUpdater {
                val updater = rows.createFolderUpdater()
                return object : BackendFolderUpdater by updater {
                    override fun close() {
                        updater.close()
                        if (++attempts == 1) throw MessagingException("visibility failed")
                    }
                }
            }
        }
        val command = CommandRefreshFolderList(backend)
        assertFailsWith<MessagingException> { command.refreshFolderList() }
        assertEquals(listOf(Pop3Folder.INBOX), rows.getFolderServerIds())
        command.refreshFolderList() // duplicate insertion would throw in InMemoryBackendStorage
        assertEquals(2, attempts)
        assertEquals(listOf(Pop3Folder.INBOX), rows.getFolderServerIds())
    }
}
