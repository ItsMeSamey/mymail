package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.mail.store.imap.ImapMessage
import app.smallthings.email.legacy.mail.store.imap.OpenMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandSearchGenerationTest {
    @Test
    fun matchedUidsAndGenerationComeFromOneReadOnlySelection() {
        val folder = object : TestImapFolder("Synthetic") {
            override fun searchStrict(queryString: String, performFullTextSearch: Boolean): List<ImapMessage> {
                assertEquals(OpenMode.READ_ONLY, mode)
                assertEquals("only in body", queryString)
                assertTrue(performFullTextSearch)
                return listOf(getMessage("3"), getMessage("27"))
            }

            override fun getUidValidity(): Long {
                assertEquals(OpenMode.READ_ONLY, mode)
                return 101L
            }
        }
        val search = CommandSearch(TestImapStore().also { it.addFolder(folder) })
        val result = search.searchWithGeneration("Synthetic", "only in body", true)
        assertEquals(listOf("27", "3"), result.serverIds)
        assertEquals(101L, result.uidValidity)
        assertTrue(folder.isClosed)
    }
}
