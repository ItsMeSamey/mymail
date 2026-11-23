package app.smallthings.email.legacy.ui.settings

import android.app.Application
import androidx.recyclerview.widget.RecyclerView
import com.mikepenz.fastadapter.FastAdapter
import com.mikepenz.fastadapter.GenericItem
import com.mikepenz.fastadapter.adapters.ItemAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class SettingsListMoveTest {
    @Test
    fun `forward drag preserves identity and notifies each neighbouring move`() {
        val fixture = fixture()

        moveSettingsListItem(fixture.items, 1, 3)

        fixture.assertOrder(0, 2, 3, 1, 4)
        assertEquals(listOf(Triple(2, 1, 1), Triple(3, 2, 1)), fixture.moves)
    }

    @Test
    fun `backward drag preserves identity and notifies each neighbouring move`() {
        val fixture = fixture()

        moveSettingsListItem(fixture.items, 3, 1)

        fixture.assertOrder(0, 3, 1, 2, 4)
        assertEquals(listOf(Triple(2, 3, 1), Triple(1, 2, 1)), fixture.moves)
    }

    @Test
    fun `stationary drag leaves items and notifications unchanged`() {
        val fixture = fixture()

        moveSettingsListItem(fixture.items, 2, 2)

        fixture.assertOrder(0, 1, 2, 3, 4)
        assertEquals(emptyList<Triple<Int, Int, Int>>(), fixture.moves)
    }

    @Test
    fun `successive drag callbacks can reverse without losing neighbouring rows`() {
        val fixture = fixture()

        moveSettingsListItem(fixture.items, 1, 2)
        moveSettingsListItem(fixture.items, 2, 3)
        moveSettingsListItem(fixture.items, 3, 1)

        fixture.assertOrder(0, 1, 2, 3, 4)
        assertEquals(
            listOf(Triple(2, 1, 1), Triple(3, 2, 1), Triple(2, 3, 1), Triple(1, 2, 1)),
            fixture.moves,
        )
    }

    private fun fixture(): Fixture {
        val items = ItemAdapter<GenericItem>()
        val adapter = FastAdapter.with(items)
        val original = List(5) { index ->
            SettingsActionItem(index.toLong() + 1L, "Row $index", 0, 0)
        }
        items.add(original)
        val moves = mutableListOf<Triple<Int, Int, Int>>()
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) {
                moves += Triple(fromPosition, toPosition, itemCount)
            }
        })
        return Fixture(items, adapter, original, moves)
    }

    private class Fixture(
        val items: ItemAdapter<GenericItem>,
        // Keep the actual RecyclerView adapter and its observer alive throughout each drag.
        val adapter: FastAdapter<GenericItem>,
        val original: List<SettingsActionItem>,
        val moves: MutableList<Triple<Int, Int, Int>>,
    ) {
        fun assertOrder(vararg indexes: Int) {
            assertEquals(indexes.size, items.adapterItems.size)
            assertEquals(indexes.size, adapter.itemCount)
            indexes.forEachIndexed { position, originalIndex ->
                assertSame(original[originalIndex], items.adapterItems[position])
            }
        }
    }
}
