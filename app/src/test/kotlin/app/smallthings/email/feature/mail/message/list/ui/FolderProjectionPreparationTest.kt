package app.smallthings.email.legacy.ui.messagelist

import org.junit.Assert.assertEquals
import org.junit.Test

class FolderProjectionPreparationTest {
    @Test fun visibleRowsLeadBoundedHeadAndTailWithoutDuplicatePositions() {
        assertEquals(listOf(901, 900, 0, 1, 2, 3, 4, 5, 6, 7, 9998, 9999),
            folderProjectionPositions(10000, listOf(901, 900, 899)))
        assertEquals(listOf(0, 1, 2), folderProjectionPositions(3, listOf(-1, 0, 0, 1)))
        assertEquals(emptyList<Int>(), folderProjectionPositions(0, listOf(3)))
    }

    @Test fun newMailDisplacesTheLastHeadRowAndKeepsTheTail() {
        val original = (0 until 40).toList()
        fun ids(rows: List<Int>) = folderProjectionPositions(rows.size, emptyList()).map(rows::get)
        val before = ids(original)
        val after = ids(listOf(100) + original)
        assertEquals(listOf(7), before - after.toSet())
        assertEquals(listOf(100), after - before.toSet())
        assertEquals(listOf(38, 39), after.takeLast(2))
    }
}
