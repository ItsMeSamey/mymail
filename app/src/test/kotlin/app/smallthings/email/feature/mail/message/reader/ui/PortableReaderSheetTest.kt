package app.smallthings.email.legacy.ui.messageview

import android.app.Application
import android.app.Dialog
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.feature.mail.message.reader.api.ui.component.organism.showReaderSheet
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.feature.mail.message.reader.api.domain.MessageReaderAction
import app.smallthings.email.feature.mail.message.reader.impl.ui.molecule.DefaultMessageReaderBottomSheet
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.ui.helper.SizeFormatter
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.RaisedIconAction
import org.smallthingz.ui.SettingsActionRow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class PortableReaderSheetTest {
    @get:Rule val visible = RobolectricVisibleWindowRule()

    private fun children(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(children(view.getChildAt(i)))
    }

    private fun root(dialog: Dialog) = dialog.findViewById<ViewGroup>(android.R.id.content)!!

    private fun focus(dialog: Dialog, focused: Boolean) {
        shadowOf(Looper.getMainLooper()).idle()
        val decor = requireNotNull(dialog.window).decorView
        val impl = View::class.java.getMethod("getViewRootImpl").invoke(decor)
        Shadow.extract<ShadowViewRootImpl>(impl).callWindowFocusChanged(focused)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun repliesStayWithTheResumedWindowAndRetireOnce() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            activity.setTheme(R.style.Theme_Email_Light)
            val anchor = View(activity)
            activity.setContentView(anchor)
            val selected = mutableListOf<MessageReaderAction>()
            var closed = 0
            val sheet = DefaultMessageReaderBottomSheet.show(anchor,
                persistentSetOf(MessageReaderAction.Reply, MessageReaderAction.ReplyAll), selected::add, { closed++ })
            focus(sheet, true)
            val reply = children(root(sheet)).filterIsInstance<SettingsActionRow>().last()
            assertEquals(activity.getString(R.string.reader_action_reply_all), reply.contentDescription)
            focus(sheet, false)
            reply.performClick()
            assertTrue(selected.isEmpty())
            focus(sheet, true)
            host.pause()
            reply.performClick()
            assertTrue(selected.isEmpty())
            host.resume().visible()
            focus(sheet, true)
            assertTrue(reply.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            reply.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(MessageReaderAction.ReplyAll), selected)
            assertEquals(1, closed)
            assertFalse(sheet.isShowing)
        }
    }

    @Test fun attachmentsExposeDistinctOperationsAndRetireInactiveControls() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            activity.setTheme(R.style.Theme_Email_Dark)
            val anchor = View(activity)
            activity.setContentView(anchor)
            fun part(name: String, uri: Uri, unavailable: Boolean = false) =
                AttachmentViewInfo("application/pdf", name, 1200, uri, false, null, false, unavailable)
            val unavailable = part("unavailable.pdf", Uri.EMPTY, true)
            val locked = part("private.pdf", Uri.parse("content://fixture/locked"))
            val ordinary = part("receipt.pdf", Uri.parse("content://fixture/receipt"))
            val opens = mutableListOf<AttachmentViewInfo>()
            val saves = mutableListOf<AttachmentViewInfo>()
            var bulk = 0
            var dismissed = 0
            fun sheet(vararg items: AttachmentListItemModel) = AttachmentListModalBottomSheet(anchor,
                persistentListOf(*items), SizeFormatter(activity.resources), { dismissed++ },
                opens::add, saves::add, { bulk++ })
            val dialog = sheet(AttachmentListItemModel(unavailable, false),
                AttachmentListItemModel(locked, true), AttachmentListItemModel(ordinary, false))
            focus(dialog, true)
            val contents = root(dialog)
            val rows = children(contents).filterIsInstance<SettingsActionRow>().toList()
            assertEquals(3, rows.size)
            assertEquals("unavailable.pdf", rows[0].titleView.text.toString())
            assertEquals(activity.getString(R.string.reader_attachment_unavailable), rows[0].detailView.text.toString())
            assertFalse(rows[0].isClickable)
            assertFalse(rows[0].isFocusable)
            val controls = children(rows[1]).filterIsInstance<RaisedIconAction>().toList()
            assertEquals(listOf(activity.getString(R.string.locked_attach_unlock),
                activity.getString(R.string.save_attachment_action)), controls.map { it.contentDescription })
            assertTrue(controls.all { it.isFocusable && it.isClickable && it.drawable != null })
            val panel = contents.getChildAt(0)
            panel.layoutDirection = View.LAYOUT_DIRECTION_RTL
            val dp = activity.resources.displayMetrics.density
            panel.measure(View.MeasureSpec.makeMeasureSpec((304 * dp).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec((420 * dp).toInt(), View.MeasureSpec.AT_MOST))
            panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
            val positions = controls.map { IntArray(2).also(it::getLocationInWindow) }
            assertTrue(controls.all { it.width >= (48 * dp).toInt() && it.height >= (48 * dp).toInt() })
            assertTrue(kotlin.math.abs(positions[1][0] - positions[0][0]) >= controls[0].width)
            val saveAll = children(contents).filterIsInstance<MaterialActionButton>().single()
            assertEquals(activity.getString(R.string.message_view_attachments_save_all), saveAll.label)
            focus(dialog, false)
            controls.forEach { it.performClick() }
            saveAll.performClick()
            assertTrue(opens.isEmpty() && saves.isEmpty() && bulk == 0)
            focus(dialog, true)
            controls[0].performClick()
            controls[1].performClick()
            rows[2].performClick()
            saveAll.performClick()
            assertEquals(listOf(locked, ordinary), opens)
            assertEquals(listOf(locked), saves)
            assertEquals(1, bulk)
            dialog.dismiss()
            shadowOf(Looper.getMainLooper()).idle()
            controls[1].performClick()
            saveAll.performClick()
            assertEquals(1, saves.size)
            assertEquals(1, bulk)
            assertEquals(1, dismissed)
            val none = sheet(AttachmentListItemModel(unavailable, false), AttachmentListItemModel(locked, true))
            focus(none, true)
            assertTrue(children(root(none)).none { it is MaterialActionButton })
            none.onBackPressed()
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
            assertFalse(none.isShowing)
            assertEquals(2, dismissed)
        }
    }
    @Test fun nestedTouchOwnerCanRejectSheetDragging() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            activity.setTheme(R.style.Theme_Email_Light)
            val anchor = View(activity)
            activity.setContentView(anchor)
            var disallow = true
            var cancels = 0
            var closes = 0
            val child = object : View(activity) {
                override fun onTouchEvent(e: MotionEvent): Boolean {
                    if (e.actionMasked == MotionEvent.ACTION_DOWN && disallow) parent.requestDisallowInterceptTouchEvent(true)
                    if (e.actionMasked == MotionEvent.ACTION_CANCEL) cancels++
                    return true
                }
            }.apply { minimumHeight = 190 }
            val sheet = showReaderSheet(anchor, { closes++ }) { SheetContentSlots(child) }
            focus(sheet, true)
            val panel = root(sheet).getChildAt(0) as ViewGroup
            panel.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.AT_MOST))
            panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
            val origin = IntArray(2).also(child::getLocationInWindow)
            val parentOrigin = IntArray(2).also(panel::getLocationInWindow)
            val x = (origin[0] - parentOrigin[0] + 8).toFloat()
            val y = (origin[1] - parentOrigin[1] + 8).toFloat()
            var down = android.os.SystemClock.uptimeMillis()
            fun send(action: Int, offset: Int, distance: Int) {
                val event = MotionEvent.obtain(down, down + offset, action, x, y + distance, 0)
                try { panel.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            fun drag() {
                send(MotionEvent.ACTION_DOWN, 0, 0)
                send(MotionEvent.ACTION_MOVE, 25, 130)
            }
            drag()
            send(MotionEvent.ACTION_UP, 60, 155)
            assertEquals(0, cancels)
            assertTrue(sheet.isShowing)
            disallow = false
            down += 160
            drag()
            assertEquals(1, cancels)
            assertTrue(panel.translationY > 0)
            val fingers = Array(2) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val points = Array(2) { i -> MotionEvent.PointerCoords().apply { this.x = x + i * 12; this.y = y + 130 } }
            val second = MotionEvent.obtain(down, down + 40, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                2, fingers, points, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { panel.dispatchTouchEvent(second) } finally { second.recycle() }
            send(MotionEvent.ACTION_UP, 55, 170)
            assertEquals(0f, panel.translationY)
            assertTrue(sheet.isShowing)
            down += 160
            drag()
            send(MotionEvent.ACTION_UP, 60, 155)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
            assertEquals(2, cancels)
            assertFalse(sheet.isShowing)
            assertEquals(1, closes)
        }
    }

}
