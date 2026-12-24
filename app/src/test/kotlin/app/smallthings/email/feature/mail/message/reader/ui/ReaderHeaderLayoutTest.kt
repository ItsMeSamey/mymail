package app.smallthings.email.legacy.ui.messageview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderHeaderLayoutTest {
    @Test
    fun countKeepsPriorityAndMirrorsInTightRows() {
        for (width in 0..32) {
            for (count in 0..width) {
                val slot = ReaderHeaderLayout.nameSlot(width, count, 8)
                if (width > count) assertTrue(slot.width > 0)
                for (name in 0..slot.width) {
                    val ltr = ReaderHeaderLayout.positions(width, name, count, slot.gap, rtl = false)
                    val rtl = ReaderHeaderLayout.positions(width, name, count, slot.gap, rtl = true)
                    assertEquals(width - name, rtl.nameLeft)
                    assertEquals(width - ltr.countLeft - count, rtl.countLeft)
                    assertTrue(rtl.countLeft >= 0)
                    if (name == 0) assertEquals(0, ltr.countLeft)
                }
            }
        }
    }

    @Test
    fun inlineDateAccountsForCryptoAndRoundedTextReserve() {
        assertFalse(ReaderHeaderLayout.inlineDate(229, 70, -1, 12f, 1f))
        assertTrue(ReaderHeaderLayout.inlineDate(230, 70, -1, 12f, 1f))
        assertFalse(ReaderHeaderLayout.inlineDate(288, 70, 24, 18.8f, 1f))
        assertTrue(ReaderHeaderLayout.inlineDate(289, 70, 24, 18.8f, 1f))
        assertFalse(ReaderHeaderLayout.inlineDate(500, -1, -1, 12f, 1f))
    }
}
