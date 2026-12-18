package app.smallthings.email.legacy.ui.settings.general

import app.smallthings.email.core.android.testing.RobolectricTest
import java.util.PriorityQueue
import org.junit.Assert.assertEquals
import org.junit.Test

class QuotaCandidateWindowTest : RobolectricTest() {
    private data class Key(val date: Long, val account: Long, val id: Long)

    @Test
    fun nativeBoundedWindowsMatchPriorHeapAcrossPageBoundaries() {
        val order = compareBy<Key> { it.date }.thenBy { it.account }.thenBy { it.id }
        val rows = List(681) { i ->
            val date = if (i == 128) Long.MIN_VALUE else ((i * 7) % 11).toLong()
            Key(date, (i % 5).toLong(), Long.MAX_VALUE - i)
        }
        for (visit in listOf(rows, rows.reversed(), rows.sortedWith(order))) {
            for (limit in listOf(1, 8, 59, 100)) {
                val baseline = PriorityQueue(order.reversed())
                val window = QuotaCandidateWindow<Key>(limit)
                for (row in visit) {
                    baseline.add(row)
                    if (baseline.size > limit) baseline.remove()
                    window.add(row.date, row.account, row.id, row)
                }
                assertEquals(baseline.sortedWith(order), window.finish())
            }
        }
    }

    @Test
    fun shortAndEmptyWindowsDoNotEmitUninitializedSlots() {
        assertEquals(emptyList<Key>(), QuotaCandidateWindow<Key>(100).finish())
        val window = QuotaCandidateWindow<String>(5)
        window.add(1, 2, Long.MAX_VALUE, "later")
        window.add(1, 2, 2, "earlier")
        window.add(1, 1, Long.MAX_VALUE, "other account")
        assertEquals(listOf("other account", "earlier", "later"), window.finish())
    }
}
