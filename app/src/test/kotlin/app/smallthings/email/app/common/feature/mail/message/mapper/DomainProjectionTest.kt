package app.smallthings.email.app.common.feature.mail.message.mapper

import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.mail.message.MessageDownloadState
import app.smallthings.email.feature.mail.message.MessageFlag
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainProjectionTest : RobolectricTest() {
    @Test
    fun nativePlanKeepsOrderedFlagsAndFullWinsOverPartial() {
        val base = listOf(
            MessageFlag.Read, MessageFlag.Starred, MessageFlag.Answered, MessageFlag.Forwarded,
            MessageFlag.Draft, MessageFlag.Deleted,
        )
        val extras = listOf(
            Flag.X_DESTROYED, Flag.X_SEND_FAILED, Flag.X_SEND_IN_PROGRESS, Flag.X_REMOTE_COPY_STARTED,
            Flag.X_MIGRATED_FROM_V50, Flag.X_DRAFT_OPENPGP_INLINE, Flag.X_SUBJECT_DECRYPTED,
        )
        assertEquals(base + extras.map { MessageFlag.CustomFlag(it.name) }, DomainProjection.flags(0xffff).toList())
        assertTrue(DomainProjection.flags(1 shl Flag.RECENT.ordinal).isEmpty())
        val partial = 1 shl Flag.X_DOWNLOADED_PARTIAL.ordinal
        val full = 1 shl Flag.X_DOWNLOADED_FULL.ordinal
        assertEquals(MessageDownloadState.ENVELOPE, DomainProjection.download(0))
        assertEquals(MessageDownloadState.PARTIAL, DomainProjection.download(partial))
        assertEquals(MessageDownloadState.FULL, DomainProjection.download(full))
        assertEquals(MessageDownloadState.FULL, DomainProjection.download(partial or full))
    }

    @Test
    fun projectionKeepsExternalHeadersAndFullWidthSizeHints() {
        assertEquals(140, DomainProjection.previewUnits)
        assertTrue("content-disposition" in DomainProjection.modeledHeaders)
        assertFalse("x-original-to" in DomainProjection.modeledHeaders)
        assertEquals(Long.MAX_VALUE, MessageExtractor.domainAttachmentSize("9223372036854775807"))
        assertEquals(12L, MessageExtractor.domainAttachmentSize("١٢"))
        assertEquals(0L, MessageExtractor.domainAttachmentSize("-1"))
        assertEquals(0L, MessageExtractor.domainAttachmentSize("9223372036854775808"))
    }
}
