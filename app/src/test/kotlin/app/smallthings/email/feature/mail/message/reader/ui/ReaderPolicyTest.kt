package app.smallthings.email.legacy.ui.messageview

import androidx.viewpager2.widget.ViewPager2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReaderPolicyTest {
    @Test
    fun selectedPageSettlesBeforeDiffCommitsAndTeardownUsesTheRightOrder() {
        val idle = ViewPager2.SCROLL_STATE_IDLE
        val drag = ViewPager2.SCROLL_STATE_DRAGGING
        val settling = ViewPager2.SCROLL_STATE_SETTLING
        assertEquals(0x65432, ReaderPagerWire.pane(1, idle, false))
        assertEquals(0x6432, ReaderPagerWire.pane(2, idle, false))
        assertEquals(0x827, ReaderPagerWire.pane(3, idle, true))
        assertEquals(0xc9, ReaderPagerWire.pane(4, idle, true))
        assertEquals(0xba, ReaderPagerWire.pane(4, drag, true))
        assertEquals(0, ReaderPagerWire.pane(5, drag, true))
        assertEquals(13, ReaderPagerWire.pane(5, settling, true))
        assertEquals(0, ReaderPagerWire.pane(5, settling, false))
        assertEquals(9, ReaderPagerWire.pane(5, idle, true))
    }

    @Test
    fun retentionNeverSubstitutesForSelectedOwnerAndPart() {
        assertEquals(2, ReaderPagerWire.renewal(0, 1, -1, 0))
        assertEquals(0, ReaderPagerWire.renewal(1, 1, -1, 0))
        assertEquals(-1, ReaderPagerWire.direction(4, 4, -1))
        assertEquals(-1, ReaderPagerWire.adjacent(2, 3, 1))
        assertEquals(2, ReaderPagerWire.projection(48 * 1024, 2, false))
        assertEquals(1, ReaderPagerWire.projection(48 * 1024, 2, true))
        assertEquals(0, ReaderPagerWire.projection(48 * 1024 + 1, 1, false))
        val id = (1L shl 32) + 1
        assertTrue(ReaderPagerWire.reuse(id, id, false, false))
        assertFalse(ReaderPagerWire.reuse(id, 1L, false, false))
        assertFalse(ReaderPagerWire.reuse(id, id, true, false))
        assertFalse(ReaderPagerWire.reuse(id, id, false, true))
    }

    @Test
    fun forecastAndStaleContactAuthorizationCannotGrantImages() {
        val forecast = ReaderPresentation.headerImages(0, 0, true, false, false)
        assertEquals(0x11, forecast)
        assertEquals(1, ReaderPresentation.headerImages(forecast and 7, 4, false, false, false))
        assertEquals(0x20, ReaderPresentation.headerImages(forecast and 7, 1, false, false, false))
        assertEquals(0, ReaderPresentation.headerImages(0, 4, false, true, false))
        assertEquals(0x52, ReaderPresentation.headerImages(0, 4, false, false, false))
        assertEquals(7, ReaderPresentation.document(7, 6, true, false))
        assertEquals(7, ReaderPresentation.document(7, 6, false, true))
        assertEquals(0x3f, ReaderPresentation.document(7, 6, false, false))
        val checked = ReaderPresentation.contact(2, 4, true, true)
        assertEquals(3, checked)
        assertEquals(0, ReaderPresentation.contact(checked, 5, true, false))
        assertEquals(0, ReaderPresentation.contact(checked, 5, false, true))
    }
}
