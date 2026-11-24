package app.smallthings.email.visual

import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.ui.R
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class ReaderPhysicalGestureTest {
    private val ins = InstrumentationRegistry.getInstrumentation()

    @Suppress("DEPRECATION")
    @Test fun pinchAndPanStoredWideBodyInBothDirections() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-reader-gestures")
        check(args.getString("visualFixture") == "reader-physical-gestures")
        check(args.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
        val context = ins.targetContext
        VisualFixtureAdapter.assertIsolatedPackage(context)
        fun noLiveActivity() = ins.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            check(Stage.values().filter { it != Stage.DESTROYED }.all { stage ->
                monitor.getActivitiesInStage(stage).none { it.packageName == context.packageName }
            })
        }
        noLiveActivity()
        val session = HomeOverviewVisualFixtures.seed(context)
        try {
            val subject = "Wide synthetic layout"
            val uid = "09-gesture-test"
            val html = buildString {
                append("<html><body><table width='1440' style='width:1440px'>")
                repeat(65) { append("<tr><td width='700'>Left test cell</td><td width='740'>Right test cell</td></tr>") }
                append("</table></body></html>")
            }
            val raw = listOf("From: author@example.invalid", "To: reader@example.invalid", "Subject: " + subject,
                "Date: Tue, 1 Jan 2030 12:03:00 +0000", "Message-ID: <gesture@example.invalid>",
                "MIME-Version: 1.0", "Content-Type: text/html; charset=utf-8", "", html).joinToString("\r\n")
            val folder = GlobalContext.get().get<BackendStorageFactory>().createBackendStorage(session.accountId).getFolder("inbox")
            session.assertOwnedAccountsOnly()
            check(uid !in folder.getMessageServerIds())
            val message = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }.apply { this.uid = uid }
            runBlocking { folder.saveMessage(message, MessageDownloadState.FULL) }
            IsolatedVisualDisplay.runIfRequested {
                val c = WindowCapture(ins, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                val home = IsolatedVisualDisplay.startActivity(session.homeIntent()) as MessageHomeActivity
                val decor = home.window.decorView as ViewGroup
                val row = await("stored wide email row", c) {
                    val list = home.findViewById<RecyclerView>(R.id.message_list) ?: return@await null
                    (0 until list.childCount).map(list::getChildAt).filterIsInstance<ViewGroup>().firstOrNull { group ->
                        group.descendants.filterIsInstance<TextView>().any { it.text.toString().contains(subject) }
                    }?.getChildAt(0)?.takeIf { it.isShown && it.isClickable }
                }
                c.onMain { IsolatedVisualDisplay.beforeLocalInput(home, decor); check(row.performClick()) }
                fun current(): WebView? {
                    val container = home.findViewById<ViewGroup>(R.id.message_view_container) ?: return null
                    return container.descendants.filterIsInstance<ViewGroup>().firstOrNull {
                        it.id == R.id.message_view && it.findViewById<TextView>(R.id.subject)?.text?.toString() == subject
                    }?.findViewById<WebView>(R.id.message_content)?.takeIf {
                        it.isShown && it.progress == 100 && it.contentHeight > 300 && it.url?.startsWith("about:blank?email-reader=") == true
                    }
                }
                val web = await("wide committed reader", c, ::current)
                val pager = c.onMain { home.findViewById<ViewGroup>(R.id.message_viewpager) }
                val pages = c.onMain { pager.descendants.filterIsInstance<RecyclerView>().first() }
                fun selectedPage(): Int {
                    val centered = pages.findChildViewUnder(pages.width / 2f, pages.height / 2f) ?: return RecyclerView.NO_POSITION
                    return pages.getChildAdapterPosition(centered)
                }
                val originalDirection = c.onMain { pager.layoutDirection }
                val page = c.onMain { selectedPage().also { check(it != RecyclerView.NO_POSITION) } }
                val samples = JSONArray()
                try {
                    val oldScale = c.onMain { web.scale }
                    val pinchBounds = bounds(web, decor, c)
                    val y = pinchBounds.exactCenterY()
                    val down = SystemClock.uptimeMillis()
                    fun send(action: Int, xs: List<Float>, localY: Float, time: Long) = c.onMain {
                        IsolatedVisualDisplay.beforeLocalInput(home, decor)
                        val props = Array(xs.size) { i -> MotionEvent.PointerProperties().apply {
                            id = i; toolType = MotionEvent.TOOL_TYPE_FINGER
                        } }
                        val coords = Array(xs.size) { i -> MotionEvent.PointerCoords().apply {
                            x = xs[i]; this.y = localY; pressure = 1f; size = .08f
                        } }
                        val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, xs.size, props, coords,
                            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                        try { check(decor.dispatchTouchEvent(event)) } finally { event.recycle() }
                    }
                    val mid = pinchBounds.exactCenterX()
                    val initial = pinchBounds.width() * .075f
                    val spread = pinchBounds.width() * .38f
                    send(MotionEvent.ACTION_DOWN, listOf(mid - initial), y, down)
                    send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), listOf(mid - initial, mid + initial), y, down)
                    for (step in 1..16) {
                        SystemClock.sleep(17)
                        val gap = initial + (spread - initial) * step / 16f
                        send(MotionEvent.ACTION_MOVE, listOf(mid - gap, mid + gap), y, down)
                    }
                    send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), listOf(mid - spread, mid + spread), y, down)
                    send(MotionEvent.ACTION_UP, listOf(mid - spread), y, down)
                    val zoomed = await("Chromium zoom from two pointers", c) { web.scale.takeIf { it > oldScale * 1.08f } }
                    for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
                        c.onMain { pager.layoutDirection = direction }
                        await("same selected page in local direction", c) {
                            true.takeIf { pager.layoutDirection == direction && !pager.isLayoutRequested && selectedPage() == page && current() === web }
                        }
                        val b = bounds(web, decor, c)
                        val startX = c.onMain { web.scrollX }
                        val sign = c.onMain { if (web.canScrollHorizontally(1)) 1 else if (web.canScrollHorizontally(-1)) -1 else 0 }
                        check(sign != 0) { "Zoomed wide HTML cannot pan" }
                        val x0 = b.exactCenterX() + b.width() * .22f * sign
                        val x1 = b.exactCenterX() - b.width() * .22f * sign
                        val pan = SystemClock.uptimeMillis()
                        send(MotionEvent.ACTION_DOWN, listOf(x0), b.exactCenterY(), pan)
                        for (step in 1..12) {
                            SystemClock.sleep(18)
                            send(MotionEvent.ACTION_MOVE, listOf(x0 + (x1 - x0) * step / 12f), b.exactCenterY(), pan)
                        }
                        send(MotionEvent.ACTION_UP, listOf(x1), b.exactCenterY(), pan)
                        val endX = await("horizontal Chromium movement without changing mail", c) {
                            web.scrollX.takeIf { (it - startX) * sign >= 8 && selectedPage() == page && current() === web }
                        }
                        samples.put(JSONObject().put("direction", if (direction == View.LAYOUT_DIRECTION_RTL) "RTL" else "LTR")
                            .put("startX", startX).put("endX", endX).put("samePage", true))
                        SystemClock.sleep(240)
                    }
                    ins.sendStatus(0, Bundle().apply { putString("readerPhysicalGestures", JSONObject().put("initialScale", oldScale.toDouble())
                        .put("scaleAfterPinch", zoomed.toDouble()).put("pans", samples).toString()) })
                } finally { c.onMain { pager.layoutDirection = originalDirection } }
            }
        } finally { noLiveActivity(); session.close() }
    }

    private fun bounds(web: WebView, decor: View, c: WindowCapture) = c.onMain {
        val r = Rect().also { check(web.getGlobalVisibleRect(it)) }
        val origin = IntArray(2).also(decor::getLocationOnScreen)
        r.offset(-origin[0], -origin[1])
        check(r.width() >= 160 && r.height() >= 70)
        r
    }

    private fun <T : Any> await(label: String, c: WindowCapture, block: () -> T?): T {
        val end = SystemClock.uptimeMillis() + 12_000
        while (SystemClock.uptimeMillis() < end) {
            c.onMain(block)?.let { return it }
            SystemClock.sleep(16)
        }
        error("Timed out waiting for " + label)
    }
}
