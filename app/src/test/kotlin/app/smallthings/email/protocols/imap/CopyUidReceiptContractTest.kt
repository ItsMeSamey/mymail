package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.legacy.mail.store.imap.ImapResponseHelper.createImapResponseList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CopyUidReceiptContractTest {
    private val requested = setOf("4", "7", "8")

    private fun parse(vararg lines: String) =
        UidCopyResponse.parse(createImapResponseList(*lines), allowUntaggedResponse = true, expectedSourceUids = requested)

    @Test fun splitAndDescendingRangesRetainOrdinalIdentity() {
        val expected = ImapMoveReceipt(22L, mapOf("4" to "101", "7" to "102", "8" to "103"))
        assertEquals(expected, parse("* OK [COPYUID 22 4,7:8 101:103]", "A OK done"))
        assertEquals(expected, parse("A OK [COPYUID 22 4 101]", "* OK [COPYUID 22 8:7 103:102]", "B OK done"))
        assertEquals(expected, parse("* OK [COPYUID 22 4,7:8 101:103]", "A OK [COPYUID 22 4,7:8 101:103]"))
        assertEquals(ImapMoveReceipt(22, mapOf("7" to "102")), parse("A OK [COPYUID 22 7 102]"))
    }

    @Test fun successfulOmissionAndConflictingEvidenceRemainDistinct() {
        assertNull(parse("A OK accepted"))
        val unusable = ImapMoveReceipt.unusable
        assertEquals(unusable, parse("A OK [COPYUID 22 4 101]", "B OK [COPYUID 22 4 102]"))
        assertEquals(unusable, parse("A OK [COPYUID 22 4 101]", "B OK [COPYUID 23 7 102]"))
        assertEquals(unusable, parse("A OK [COPYUID 22 4,7 101,101]"))
        assertEquals(unusable, parse("A OK [COPYUID 22 4,bad 101]"))
        assertEquals(unusable, parse("A OK [COPYUID 22 4 101,garbage]"))
        assertEquals(unusable, parse("A OK [COPYUID 22 4:4294967295 1:4294967292]"))
        assertEquals(unusable, parse("A OK [COPYUID 22 4 0]"))
    }
}
