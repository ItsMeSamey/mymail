package app.smallthings.email.legacy.ui.settings.general

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageDetailRowsTest {
    @Test
    fun warningStartsAboveTheLimitAndRetainedUnknownSurvivesRefresh() {
        fun usage(bytes: Long?, hasReading: Boolean = true) = StorageDetailRows.usage(
            group = false, hasReading = hasReading, measuring = true, failed = false, bytes = bytes,
            hasEligible = true, warning = true, target = false, limitMiB = 1,
        )
        assertFalse(usage(1L shl 20).aboveWarning)
        assertTrue(usage((1L shl 20) + 1).aboveWarning)
        assertEquals(StorageDetailRows.Size.Unknown, usage(null).size)
        assertEquals(StorageDetailRows.Size.Calculating, usage(null, hasReading = false).size)
    }

    @Test
    fun failedPageKeepsSelectionAndRemovalBlocksConcurrentActions() {
        fun rows(removing: Boolean) = StorageDetailRows.rows(
            group = false, warning = false, hasItems = true, hasRemovable = true, selecting = true,
            hasSelection = true, removing = removing, loading = false, listFailed = true, failedMore = true,
            hasNext = true, usageFailed = true,
        )
        val failed = rows(false)
        assertEquals(StorageDetailRows.Page.RetryMore, failed.page)
        assertTrue(failed.cancelSelection && failed.remove && failed.retryUsage)
        val busy = rows(true)
        assertEquals(StorageDetailRows.Status.Removing, busy.status)
        assertEquals(StorageDetailRows.Page.Hidden, busy.page)
        assertFalse(busy.itemsEnabled || busy.remove || busy.retryUsage || busy.refresh || busy.editPolicy)
        assertEquals(StorageDetailRows.Item.Disabled, StorageDetailRows.item(
            group = false, selecting = true, removing = true, removable = true, browsable = true,
        ))
    }

    @Test
    fun overflowingCategorySumCannotProduceShares() {
        val reading = syntheticOverview(Long.MAX_VALUE, Long.MAX_VALUE, 3L).copy(totalBytes = 1L)
        assertNull(reading.categorySlices())
    }
}
