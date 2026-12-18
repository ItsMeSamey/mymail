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
        val rows = listOf("unavailable", "updated", "removed", "stable", "still missing", "new")
        val previous = mapOf("updated" to "old", "removed" to "old", "stable" to "same")
        val current = mapOf("new" to "first", "unavailable" to "first", "updated" to "new", "stable" to "same")
        val completed = rows.projectionMask { it != "new" }
        val inspection = InboxLoading.projectionInspectV1(completed, completed, rows.projectionMask { it in current },
            rows.projectionMask { previous[it] != current[it] }, false, false)
        val revised = (inspection ushr 24).toInt() and 0xfff
        assertThat(rows.filterIndexed { index, _ -> revised and (1 shl index) != 0 })
            .isEqualTo(listOf("unavailable", "updated", "removed"))
        assertThat(inspection.toInt() and 0xfff).isEqualTo(0b101000)
        assertThat(InboxLoading.projectionRefreshV1(completed, revised, 0)).isEqualTo(0b011000)
    }

    @Test fun duplicateInvalidationAndQuotaChangesDoNotTurnIntoARefillLoop() {
        val written = 1 or (1 shl 12)
        assertThat(InboxLoading.projectionBindV1(written, 1, 1L, true, true, false, true)).isEqualTo(-1)
        assertThat(InboxLoading.projectionBindV1(written, 1, 1L, true, false, false, true)).isEqualTo(0)
        val carried = InboxLoading.projectionBindV1(written, 2, 0x10L, false, true, false, false)
        assertThat(carried).isEqualTo(written shl 1)
        val scan = InboxLoading.projectionInspectV1(carried, carried, 3, 0, true, true)
        assertThat((scan ushr 12).toInt() and 0xfff).isEqualTo(2)
        assertThat(InboxLoading.projectionRefreshV1(carried, 0, 2)).isEqualTo(0)
        val unchanged = InboxLoading.projectionInspectV1(carried, carried, 3, 0, false, false)
        assertThat(unchanged).isEqualTo(3L)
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
