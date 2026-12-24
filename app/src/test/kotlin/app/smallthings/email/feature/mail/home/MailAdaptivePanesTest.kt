package app.smallthings.email.legacy.activity

import app.smallthings.email.legacy.activity.MailAdaptivePanes.Companion.FEED
import app.smallthings.email.legacy.activity.MailAdaptivePanes.Companion.FEED_DIVIDER
import app.smallthings.email.legacy.activity.MailAdaptivePanes.Companion.FOLDERS
import app.smallthings.email.legacy.activity.MailAdaptivePanes.Companion.FOLDER_DIVIDER
import app.smallthings.email.legacy.activity.MailAdaptivePanes.Companion.READER
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MailAdaptivePanesTest {
    private val panes = MailAdaptivePanes()

    @Test
    fun keyboardHeightDoesNotTriggerLandscapeAndLargeTypeRaisesThreshold() {
        assertFalse(panes.layout(400, 240, 1f, 1f, false, true, false, true))
        assertEquals(400, panes.width(READER))
        assertEquals(0, panes.width(FEED))
        assertEquals(-1, panes.hitDivider(67, 1, true))
        assertFalse(MailAdaptivePanes.usesSplit(2519, 3000, 2f, 1.5f, false))
        assertTrue(MailAdaptivePanes.usesSplit(2520, 3000, 2f, 1.5f, false))
        assertFalse(MailAdaptivePanes.usesSplit(1200, 0, 1f, 1f, true))
    }

    @Test
    fun hidingRailCancelsDragAndPreservesBothPreferences() {
        panes.restoreWidths(94f, 350f)
        panes.restoreWidths(Float.NaN, -1f)
        panes.layout(1200, 800, 1f, 1f, false, false, true, true)
        panes.beginDrag(FOLDER_DIVIDER, 94)
        panes.layout(1200, 800, 1f, 1f, false, false, true, false)
        panes.dragTo(148)
        panes.nudge(FOLDER_DIVIDER, 30)
        assertEquals(0, panes.width(FOLDERS))
        assertEquals(0, panes.width(FOLDER_DIVIDER))
        assertEquals(-1, panes.hitDivider(94, 1, true))
        panes.nudge(FEED_DIVIDER, 10)
        panes.layout(1200, 800, 1f, 1f, false, false, true, true)
        assertArrayEquals(floatArrayOf(94f, 360f), panes.savedWidths(), 0f)
    }

    @Test
    fun mirroredPointerAndTouchTargetsAndDragUsePhysicalPixels() {
        panes.layout(2400, 1600, 2f, 1f, true, false, true, true)
        val start = panes.left(FEED_DIVIDER)
        assertEquals(0, panes.left(READER))
        assertEquals(-1, panes.hitDivider(start - 20, 1, false))
        assertEquals(FEED_DIVIDER, panes.hitDivider(start - 20, 1, true))
        assertEquals(-1, panes.hitDivider(start, 1600, true))
        panes.beginDrag(FEED_DIVIDER, start)
        panes.dragTo(start + 12)
        panes.dragTo(start + 32)
        panes.endDrag()
        assertArrayEquals(floatArrayOf(64f, 304f), panes.savedWidths(), 0f)
    }

    @Test
    fun tinyLandscapeWindowsContainEveryPartAfterExtremeNudges() {
        for (width in 1..900) {
            assertTrue(panes.layout(width, 1, 1f, 3f, false, false, true, true))
            for (divider in listOf(FOLDER_DIVIDER, FEED_DIVIDER)) {
                panes.nudge(divider, Int.MAX_VALUE)
                panes.nudge(divider, Int.MIN_VALUE)
            }
            var edge = 0
            for (part in FOLDERS..READER) {
                assertEquals(edge, panes.left(part))
                assertTrue(panes.width(part) >= 0)
                edge += panes.width(part)
            }
            assertEquals(width, edge)
        }
    }
}
