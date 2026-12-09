package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.mail.store.imap.ImapMessage
import app.smallthings.email.legacy.mail.store.imap.OpenMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandSearchGenerationTest {
    @Test
    fun matchedUidsAndGenerationComeFromOneReadOnlySelection() {
        val providerOrder = listOf("3", "4294967295", "27", "027", "2147483648").map(::ImapMessage)
        val folder = object : TestImapFolder("Synthetic") {
            override fun searchStrict(queryString: String, performFullTextSearch: Boolean): List<ImapMessage> {
                assertEquals(OpenMode.READ_ONLY, mode)
                assertEquals("only in body", queryString)
                assertTrue(performFullTextSearch)
                return providerOrder
            }

            override fun getUidValidity(): Long {
                assertEquals(OpenMode.READ_ONLY, mode)
                return 101L
            }
        }
        val search = CommandSearch(TestImapStore().also { it.addFolder(folder) })
        val result = search.searchWithGeneration("Synthetic", "only in body", true)
        assertEquals(listOf("4294967295", "2147483648", "27", "027", "3"), result.serverIds)
        assertEquals(listOf("3", "4294967295", "27", "027", "2147483648"), providerOrder.map { it.uid })
        assertEquals(101L, result.uidValidity)
        assertTrue(folder.isClosed)
    }

    @Test
    fun legacySearchKeepsFlagsAndOrdersWithoutEditingTheProviderList() {
        val providerOrder = listOf("bad", "8", "-1", "4294967296", "08", "0").map(::ImapMessage)
        val folder = object : TestImapFolder("Synthetic") {
            override fun search(
                queryString: String?,
                requiredFlags: Set<Flag>?,
                forbiddenFlags: Set<Flag>?,
                performFullTextSearch: Boolean,
            ): List<ImapMessage> {
                assertEquals(OpenMode.READ_ONLY, mode)
                assertEquals(null, queryString)
                assertEquals(setOf(Flag.SEEN), requiredFlags)
                assertEquals(setOf(Flag.DELETED), forbiddenFlags)
                assertEquals(false, performFullTextSearch)
                return providerOrder
            }
        }
        val search = CommandSearch(TestImapStore().also { it.addFolder(folder) })
        val result = search.search("Synthetic", null, setOf(Flag.SEEN), setOf(Flag.DELETED), false)
        assertEquals(listOf("4294967296", "8", "08", "0", "-1", "bad"), result)
        assertEquals(listOf("bad", "8", "-1", "4294967296", "08", "0"), providerOrder.map { it.uid })
        assertTrue(folder.isClosed)
    }
}
