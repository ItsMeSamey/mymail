package app.smallthings.email.legacy.ui.messagelist

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test

class FolderProjectionPreparationTest {
    @Test fun visibleRowsLeadBoundedHeadAndTailWithoutDuplicatePositions() {
        assertThat(folderProjectionPositions(10000, listOf(901, 900, 899)))
            .isEqualTo(listOf(901, 900, 0, 1, 2, 3, 4, 5, 6, 7, 9998, 9999))
        assertThat(folderProjectionPositions(3, listOf(-1, 0, 0, 1))).isEqualTo(listOf(0, 1, 2))
        assertThat(folderProjectionPositions(0, listOf(3))).isEqualTo(emptyList<Int>())
    }

    @Test fun previouslyUnavailableCompletedRowIsRetriedWhenItsLocalBodyAppears() {
        val completed = setOf("unavailable", "updated", "removed", "stable", "still missing")
        val previous = mapOf("updated" to "old", "removed" to "old", "stable" to "same")
        val current = mapOf("new" to "first", "unavailable" to "first", "updated" to "new", "stable" to "same")
        assertThat(changedFolderProjectionRows(completed, previous, current))
            .isEqualTo(setOf("unavailable", "updated", "removed"))
    }

    @Test fun newMailDisplacesTheLastHeadRowAndKeepsTheTail() {
        val original = (0 until 40).toList()
        fun ids(rows: List<Int>) = folderProjectionPositions(rows.size, emptyList()).map(rows::get)
        val before = ids(original)
        val after = ids(listOf(100) + original)
        assertThat(before - after.toSet()).isEqualTo(listOf(7))
        assertThat(after - before.toSet()).isEqualTo(listOf(100))
        assertThat(after.takeLast(2)).isEqualTo(listOf(38, 39))
    }
}
