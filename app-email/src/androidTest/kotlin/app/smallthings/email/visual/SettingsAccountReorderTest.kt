package app.smallthings.email.visual

import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.view.descendants
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.settings.SettingsActivity
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsAccountReorderTest {
    @Test
    fun handleDropThenImmediateBackSurvivesFreshSettings() =
        MailBehaviorFixture.run("settings-account-reorder", "isolated-demo-settings-reorder") {
            val accounts = manager.findAll()
            check(accounts.map { it.id } == listOf(first.accountId, second))
            val names = accounts.map { checkNotNull(it.name) }
            check(names.distinct().size == 2)
            fun settingsIntent() = Intent(context, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val original = launch(settingsIntent()) as SettingsActivity
            val list = showAccountRows(original)
            val before = capture.onMain { rows(list, names) }
            check(before.map { it.name } == names && before.map { it.stableId }.distinct().size == 2)
            capture.captureActivity(original, "settings-account-reorder-before")
            val decor = original.window.decorView
            val points = capture.onMain {
                val handles = before.map { row ->
                    checkNotNull(list.findViewHolderForItemId(row.stableId)).itemView.findViewById<View>(R.id.drag_handle)
                }
                handles.mapIndexed { index, handle ->
                    val rect = Rect()
                    check(handle.getLocalVisibleRect(rect) && rect.contains(0, 0, handle.width, handle.height))
                    val xy = IntArray(2).also(handle::getLocationInWindow)
                    val root = IntArray(2).also(decor::getLocationInWindow)
                    val fraction = if (index == 0) 0.5f else 0.75f
                    (xy[0] - root[0] + handle.width / 2f) to (xy[1] - root[1] + handle.height * fraction)
                }
            }
            val (from, to) = points
            check(to.second > from.second)
            val down = SystemClock.uptimeMillis()
            fun send(action: Int, fraction: Float): Boolean {
                IsolatedVisualDisplay.beforeLocalInput(original, decor)
                val y = from.second + fraction * (to.second - from.second)
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, from.first, y, 0)
                try {
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    return decor.dispatchTouchEvent(event)
                } finally { event.recycle() }
            }
            val dragged = capture.onMain {
                val row = checkNotNull(list.findViewHolderForItemId(before.first().stableId)).itemView
                check(R.attr.state_dragged !in row.drawableState)
                check(send(MotionEvent.ACTION_DOWN, 0f))
                check(R.attr.state_dragged in row.drawableState) { "The real handle did not start dragging its account" }
                row
            }
            var unhandledMoves = 0
            for (step in 1..12) {
                SystemClock.sleep(16)
                capture.onMain {
                    // During interception, ViewGroup can return the old child’s CANCEL result.
                    // Verify the gesture remains owned by the same account throughout the move stream.
                    if (!send(MotionEvent.ACTION_MOVE, step / 12f)) unhandledMoves++
                    check(list.findViewHolderForItemId(before.first().stableId)?.itemView === dragged &&
                        R.attr.state_dragged in dragged.drawableState) { "Account drag selection lost during move $step" }
                }
            }
            val (dropReturn, backCall) = capture.onMain {
                // onMove must already have exchanged these exact IDs. The production drop enqueues the save.
                check(accountPositions(list).map { list.adapter!!.getItemId(it) } == before.reversed().map { it.stableId })
                check(send(MotionEvent.ACTION_UP, 1f)) { "The active account drag did not consume its release" }
                val returned = System.nanoTime()
                val back = System.nanoTime()
                original.onBackPressedDispatcher.onBackPressed()
                returned to back
            }
            // No repository access, worker barrier, old-activity teardown wait or screenshot between drop and relaunch.
            val reopened = IsolatedVisualDisplay.startActivity(settingsIntent()) as SettingsActivity
            check(reopened !== original)
            val next = showAccountRows(reopened)
            until("prior Settings destroyed and reordered account holders visible") { capture.onMain {
                original.isDestroyed && reopened.hasWindowFocus() && rows(next, names) == before.reversed()
            } }
            check(manager.findAll().map { it.id } == accounts.reversed().map { it.id })
            capture.captureActivity(reopened, "settings-account-reorder-reopened")
            check(capture.onMain { rows(next, names) == before.reversed() })
            instrumentation.sendStatus(0, Bundle().apply {
                putString("emailSettingsReorder", JSONObject().put("route", "settings-account-reorder")
                    .put("movesDispatched", 12).put("movesReturningFalse", unhandledMoves)
                    .put("dropReturnToBackCallNanos", backCall - dropReturn)
                    .put("freshActivity", true).put("oldDestroyed", true)
                    .put("renderedAndRepositoryOrderReversed", true).toString())
            })
        }

    private data class Row(val name: String, val stableId: Long)

    private fun accountPositions(list: RecyclerView): List<Int> {
        val adapter = list.adapter ?: return emptyList()
        check(adapter.hasStableIds())
        return (0 until adapter.itemCount).filter { adapter.getItemViewType(it) == R.id.settings_list_account_item }
    }

    private fun MailBehaviorFixture.rows(list: RecyclerView, names: List<String>): List<Row> {
        val adapter = list.adapter ?: return emptyList()
        return accountPositions(list).mapNotNull { pos ->
            val holder = list.findViewHolderForAdapterPosition(pos) ?: return@mapNotNull null
            val root = holder.itemView as? ViewGroup ?: return@mapNotNull null
            val label = root.descendants.mapNotNull { if (visible(it)) text(it) else null }.singleOrNull { it in names }
                ?: return@mapNotNull null
            val id = adapter.getItemId(pos)
            if (holder.itemId != id || id == RecyclerView.NO_ID) return@mapNotNull null
            Row(label, id)
        }
    }

    private fun MailBehaviorFixture.showAccountRows(host: SettingsActivity): RecyclerView {
        until("two adjacent synthetic settings accounts") { capture.onMain {
            val list = host.findViewById<RecyclerView>(R.id.settings_list) ?: return@onMain false
            val positions = accountPositions(list)
            host.hasWindowFocus() && positions.size == 2 && positions[1] == positions[0] + 1
        } }
        val list = capture.onMain { checkNotNull(host.findViewById<RecyclerView>(R.id.settings_list)) }
        capture.onMain {
            (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(accountPositions(list).first(), 0)
        }
        until("laid out synthetic account handles") { capture.onMain {
            !list.isLayoutRequested && accountPositions(list).let { positions ->
                positions.size == 2 && positions.all { pos ->
                    val handle = list.findViewHolderForAdapterPosition(pos)?.itemView?.findViewById<View>(R.id.drag_handle)
                    handle != null && visible(handle) && handle.width > 0 && handle.height > 0
                }
            }
        } }
        return list
    }
}
