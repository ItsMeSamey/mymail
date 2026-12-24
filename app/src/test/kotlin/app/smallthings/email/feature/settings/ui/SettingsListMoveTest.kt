package app.smallthings.email.legacy.ui.settings

import android.app.Application
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.feature.account.AccountIdFactory
import org.mockito.kotlin.mock
import app.smallthings.email.legacy.ui.settings.SettingsHome.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

        fixture.move(1, 3)

        fixture.assertOrder(0, 2, 3, 1, 4)
        assertEquals(listOf(Triple(2, 1, 1), Triple(3, 2, 1)), fixture.moves)
    }

    @Test
    fun `backward drag preserves identity and notifies each neighbouring move`() {
        val fixture = fixture()

        fixture.move(3, 1)

        fixture.assertOrder(0, 3, 1, 2, 4)
        assertEquals(listOf(Triple(2, 3, 1), Triple(1, 2, 1)), fixture.moves)
    }

    @Test
    fun `stationary drag leaves items and notifications unchanged`() {
        val fixture = fixture()

        fixture.move(2, 2)

        fixture.assertOrder(0, 1, 2, 3, 4)
        assertEquals(emptyList<Triple<Int, Int, Int>>(), fixture.moves)
    }

    @Test
    fun `successive drag callbacks can reverse without losing neighbouring rows`() {
        val fixture = fixture()

        fixture.move(1, 2)
        fixture.move(2, 3)
        fixture.move(3, 1)

        fixture.assertOrder(0, 1, 2, 3, 4)
        assertEquals(
            listOf(Triple(2, 1, 1), Triple(3, 2, 1), Triple(2, 3, 1), Triple(1, 2, 1)),
            fixture.moves,
        )
    }

    private fun fixture(): Fixture {
        val original = List(5) { index ->
            SettingsAccount(AccountIdFactory.create(), "Row $index", "$index@example.org")
        }
        val recycler = RecyclerView(ApplicationProvider.getApplicationContext<Application>())
        val adapter = SettingsHomeAdapter(recycler, mock(), mock(), original, { _, _ -> }, { false }, { _, _, _ -> })
        recycler.adapter = adapter
        val first = (0 until adapter.itemCount).first { adapter.row(it).action == Action.Account }
        val moves = mutableListOf<Triple<Int, Int, Int>>()
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) {
                moves += Triple(fromPosition - first, toPosition - first, itemCount)
            }
        })
        return Fixture(first, adapter, original, moves)
    }

    private class Fixture(
        val first: Int,
        val adapter: SettingsHomeAdapter,
        val original: List<SettingsAccount>,
        val moves: MutableList<Triple<Int, Int, Int>>,
    ) {
        private val stable = original.indices.map { adapter.getItemId(first + it) }

        fun move(from: Int, to: Int) {
            assertTrue(adapter.moveRow(adapter.row(first + from), first + from, first + to))
        }

        fun assertOrder(vararg indexes: Int) {
            indexes.forEachIndexed { position, originalIndex ->
                val row = adapter.row(first + position)
                assertEquals(original[originalIndex].id, adapter.accounts[row.account].id)
                assertEquals(stable[originalIndex], row.id)
            }
        }
    }
}
