package app.smallthings.email.visual

import android.view.View
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.legacy.ui.messagelist.MessageListAdapter
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.smallthings.email.core.android.account.SortType
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeSortOrderBehaviorTest {
    @Test
    fun sortSelectionChangesRenderedRowsAndSurvivesReopen() = MailBehaviorFixture.run("home-sort-order-behavior") {
        val subjectOrder = listOf("Inline image (data: URI)", "Inline image attachment",
            "Localpart of email address exceeds 64 characters", "Message details demo", "Thread", "Welcome to Email")
        val newestFirst = listOf(subjectOrder[2], subjectOrder[1], subjectOrder[0], subjectOrder[4], subjectOrder[3], subjectOrder[5])
        val other = checkNotNull(manager.findById(second))
        checkNotNull(manager.updateSync(first.accountId) {
            it.copy(sortType = SortType.SORT_DATE, sortAscending = it.sortAscending +
                mapOf(SortType.SORT_DATE to false, SortType.SORT_SUBJECT to true))
        })
        var host = launch(homeIntent)
        fun assertRows(expected: List<String>) {
            val titleId = res("message_list_first_line")
            for ((index, title) in expected.withIndex()) {
                until("rendered subject at position " + index + " = " + title) {
                    capture.onMain {
                        val list = host.findViewById<RecyclerView>(res("message_list")) ?: return@onMain false
                        val adapter = list.adapter as? MessageListAdapter ?: return@onMain false
                        val positions = (0 until adapter.itemCount).filter { position ->
                            adapter.getItemById(adapter.getItemId(position)) != null
                        }
                        if (positions.size != expected.size) return@onMain false
                        val position = positions[index]
                        val row = list.findViewHolderForAdapterPosition(position)?.itemView
                        val titleView = row?.findViewById<View>(titleId)
                        if (titleView != null && visible(titleView) && text(titleView) == title && !list.isAnimating &&
                            !list.isComputingLayout && !list.hasPendingAdapterUpdates()) return@onMain true
                        if (row == null || titleView?.let(::visible) != true) list.scrollToPosition(position)
                        false
                    }
                }
            }
        }
        fun select(key: String) {
            val decor = host.window.decorView
            val direct = capture.onMain { host.findViewById<View>(res("set_sort"))?.let(::visible) == true }
            if (direct) tap(host, decor) { host.findViewById(res("set_sort")) }
            else {
                click(host, decor, host.getString(androidx.appcompat.R.string.abc_action_menu_overflow_description))
                click(host, popup(host), string("sort_by"))
            }
            click(host, popup(host), string(key))
        }
        fun assertSort(type: SortType, ascending: Boolean, order: List<String>) {
            until("persisted account sort and direction") {
                manager.findById(first.accountId)?.let { it.sortType == type && it.sortAscending[type] == ascending } == true
            }
            assertRows(order)
            val untouched = checkNotNull(manager.findById(second))
            check(untouched.sortType == other.sortType && untouched.sortAscending == other.sortAscending)
        }
        assertSort(SortType.SORT_DATE, false, newestFirst)
        select("sort_by_subject")
        assertSort(SortType.SORT_SUBJECT, true, subjectOrder)
        select("sort_by_subject")
        assertSort(SortType.SORT_SUBJECT, false, subjectOrder.reversed())
        select("sort_by_date")
        assertSort(SortType.SORT_DATE, false, newestFirst)
        select("sort_by_subject")
        assertSort(SortType.SORT_SUBJECT, false, subjectOrder.reversed())
        finish(host)
        host = launch(homeIntent)
        assertSort(SortType.SORT_SUBJECT, false, subjectOrder.reversed())
    }
}
