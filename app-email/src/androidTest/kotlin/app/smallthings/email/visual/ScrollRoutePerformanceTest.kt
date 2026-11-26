package app.smallthings.email.visual

import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.Choreographer
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.ScrollView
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
import app.smallthings.email.legacy.view.MessageWebView
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsFragment
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ScrollRoutePerformanceTest {
    private val ins = InstrumentationRegistry.getInstrumentation()

    @Test fun measureOwnedVerticalGestures() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-scroll-performance")
        check(args.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
        val route = checkNotNull(args.getString("visualFixture"))
        check(route in setOf("scroll-inbox", "scroll-reader", "scroll-account"))
        val context = ins.targetContext
        VisualFixtureAdapter.assertIsolatedPackage(context)
        noLiveActivity(context)
        val session = HomeOverviewVisualFixtures.seed(context)
        try {
            if (route == "scroll-inbox") seedInbox(session)
            if (route == "scroll-reader") PerfMail.LARGE.seed(session)
            IsolatedVisualDisplay.runIfRequested {
                val capture = WindowCapture(ins, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                PerfWindowFrames(capture).use { frames ->
                    val host = if (route == "scroll-account") IsolatedVisualDisplay.startActivity(Intent(context, AccountSettingsActivity::class.java)
                        .putExtra("accountUuid", session.accountId.toString()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    else IsolatedVisualDisplay.startActivity(session.homeIntent())
                    val view: View = when (route) {
                        "scroll-account" -> await("bound scrollable account rows", capture) {
                            (host as AccountSettingsActivity).supportFragmentManager.fragments.filterIsInstance<AccountSettingsFragment>()
                                .singleOrNull { it.isVisible && it.preferenceScreen?.key == "main" }?.listView?.takeIf {
                                    it.isLaidOut && it.childCount > 0 && it.canScrollVertically(1) }
                        }
                        "scroll-reader" -> reader(host as MessageHomeActivity, capture)
                        else -> await("long owned inbox", capture) { host.findViewById<RecyclerView>(R.id.message_list)?.takeIf {
                            it.isShown && it.isLaidOut && (it.adapter?.itemCount ?: 0) >= 24 && !it.isAnimating && it.canScrollVertically(1) } }
                    }
                    val list = view as? RecyclerView
                    var observedDelta = 0
                    val observer = object : RecyclerView.OnScrollListener() {
                        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) { observedDelta += dy }
                    }
                    capture.onMain { list?.addOnScrollListener(observer) }
                    try {
                        SystemClock.sleep(450)
                        val traveled = mutableListOf<Int>()
                        // A short Preferences screen can reach its end in one drag. Reverse at each boundary.
                        val directions = if (route == "scroll-account") listOf(true, false, true, false, true, false)
                            else listOf(true, true, false, false, true, false)
                        directions.forEachIndexed { index, forward ->
                            val fling = index >= 4
                            session.assertOwnedAccountsOnly()
                            val entry = Swipe(capture, host, view, forward, fling) { if (list != null) observedDelta else view.scrollY }.measure()
                            val displacement = entry.last - entry.initial
                            val signed = if (forward) displacement else -displacement
                            val atBoundary = capture.onMain { !view.canScrollVertically(if (forward) 1 else -1) }
                            check(signed > 0 && (signed >= entry.viewportHeight * .12f || (route == "scroll-account" && atBoundary))) {
                                "Gesture did not move intended scroll owner: " + displacement
                            }
                            traveled.add(displacement)
                            val pass = index + 1
                            val gesture = if (fling) "-fling" else "-drag"
                            frames.report(route + gesture + if (forward) "-forward" else "-backward", pass, entry.start, entry.firstMove, entry.end)
                            ins.sendStatus(0, Bundle().apply { putString("emailScrollPerf", JSONObject().put("route", route)
                                .put("pass", pass).put("forward", forward).put("viewportHeightPx", entry.viewportHeight)
                                .put("reachedBoundary", atBoundary).put("gesture", if (fling) "fling" else "drag").put("postReleaseDistancePx", entry.last - entry.releaseOffset)
                                .put("distancePx", displacement).put("firstMovementMs", (entry.firstMove - entry.start) / 1e6)
                                .put("vsyncCallbacks", entry.draws).put("movingCallbacks", entry.moves)
                                .put("maxCallbackGapMs", entry.largestGap / 1e6).put("owner", view.javaClass.simpleName)
                                .put("adapterItems", capture.onMain { list?.adapter?.itemCount ?: -1 }).toString()) })
                        }
                        if (route != "scroll-account") {
                            check(traveled.take(2).sum() > capture.onMain { view.height } * .72) { "Forward gestures did not traverse content" }
                        }
                    } finally { capture.onMain { list?.removeOnScrollListener(observer) } }
                }
            }
        } finally {
            noLiveActivity(context)
            session.close()
        }
    }

    internal fun dragReader(capture: WindowCapture, home: MessageHomeActivity, scroll: ScrollView, direction: Int) {
        Swipe(capture, home, scroll, direction == 1, false) { scroll.scrollY }.measure()
    }

    private fun seedInbox(session: HomeOverviewVisualFixtures.Session) {
        session.assertOwnedAccountsOnly()
        val folder = GlobalContext.get().get<BackendStorageFactory>().createBackendStorage(session.accountId).getFolder("inbox")
        runBlocking {
            repeat(72) { i ->
                val uid = "qa-scroll-" + i.toString().padStart(2, '0')
                check(uid !in folder.getMessageServerIds())
                val raw = listOf("From: Display Sender " + (i % 8) + " <sender" + (i % 8) + "@example.invalid>",
                    "To: reader@example.invalid", "Subject: Synthetic inbox message " + i + if (i % 3 == 0) " with a longer title for scrolling" else "",
                    "Date: Tue, 1 Jan 2030 12:" + (i % 60).toString().padStart(2,'0') + ":00 +0000", "Message-ID: <" + uid + "@example.invalid>",
                    "MIME-Version: 1.0", "Content-Type: text/plain; charset=utf-8", "", "Synthetic preview for a real locally stored row " + i + ".").joinToString("\r\n")
                val msg = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }.apply { this.uid = uid }
                folder.saveMessage(msg, MessageDownloadState.FULL)
            }
        }
        check(folder.getMessageServerIds().count { it.startsWith("qa-scroll-") } == 72)
    }

    internal fun reader(
        home: MessageHomeActivity,
        c: WindowCapture,
        subject: String = PerfMail.LARGE.subject,
        marker: String = PerfMail.LARGE.text,
        minimumHeight: Int = 3000,
    ): ScrollView {
        val row = await("long real synthetic mail row", c) {
            val list = home.findViewById<RecyclerView>(R.id.message_list) ?: return@await null
            (0 until list.childCount).map(list::getChildAt).filterIsInstance<ViewGroup>().firstOrNull { r ->
                r.descendants.filterIsInstance<TextView>().any { it.text.toString().contains(subject) }
            }?.getChildAt(0)?.takeIf { it.isShown && it.isClickable && home.window.decorView.hasWindowFocus() }
        }
        c.onMain { IsolatedVisualDisplay.beforeLocalInput(home, home.window.decorView); check(row.performClick()) }
        val web = await("full long local document", c) {
            home.findViewById<ViewGroup>(R.id.message_view_container)?.descendants?.filterIsInstance<WebView>()?.singleOrNull {
                it.id == R.id.message_content && it.isShown && it.progress == 100 && it.contentHeight > minimumHeight && it.getGlobalVisibleRect(Rect()) }
        }
        val result = CountDownLatch(1)
        var verified = false
        c.onMain { web.setFindListener { _, count, finished -> if (finished) {
            web.setFindListener(null); web.clearMatches(); verified = count > 0; result.countDown()
        } }; web.findAllAsync(marker) }
        check(result.await(4, TimeUnit.SECONDS) && verified)
        return await("actual scrolling reader parent", c) {
            generateSequence(web.parent as? View) { it.parent as? View }.filterIsInstance<ScrollView>()
                .firstOrNull { it.isShown && it.isLaidOut && it.canScrollVertically(1) }
        }
    }

    private data class Sample(var start: Long = 0, var end: Long = 0, var firstMove: Long = 0,
        var viewportHeight: Int = 0, var initial: Int = 0, var last: Int = 0, var draws: Int = 0,
        var moves: Int = 0, var releaseOffset: Int = 0, var largestGap: Long = 0)

    /** Real local DOWN/MOVE/UP. A short stationary tail limits inertial differences between runs. */
    private class Swipe(val capture: WindowCapture, val owner: android.app.Activity, val target: View,
        val forward: Boolean, val fling: Boolean, val position: () -> Int) {
        fun measure(): Sample {
            val done = CountDownLatch(1)
            val sample = Sample()
            var failure: Throwable? = null
            capture.onMain {
                val decor = owner.window.decorView
                IsolatedVisualDisplay.beforeLocalInput(owner, decor)
                check(target.rootView === decor && target.isAttachedToWindow && target.canScrollVertically(if (forward) 1 else -1))
                val bounds = Rect().also { check(target.getGlobalVisibleRect(it)) }
                val origin = IntArray(2).also(decor::getLocationOnScreen)
                bounds.offset(-origin[0], -origin[1])
                check(bounds.height() > 160)
                sample.viewportHeight = bounds.height(); sample.initial = position(); sample.last = sample.initial
                val x = bounds.exactCenterX()
                val high = bounds.top + bounds.height() * .25f
                val low = bounds.top + bounds.height() * .84f
                val from = if (forward) low else high
                val to = if (forward) high else low
                val down = SystemClock.uptimeMillis()
                fun dispatch(action: Int, y: Float) {
                    val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                    e.source = InputDevice.SOURCE_TOUCHSCREEN
                    try { check(decor.dispatchTouchEvent(e)) } finally { e.recycle() }
                }
                sample.start = System.nanoTime()
                dispatch(MotionEvent.ACTION_DOWN, from)
                var prev = sample.start
                var up = false
                var idle = 0
                val travelMs = if (fling) 215.0 else 360.0
                val releaseMs = travelMs + if (fling) 0 else 85
                val choreographer = Choreographer.getInstance()
                choreographer.postFrameCallback(object : Choreographer.FrameCallback {
                    override fun doFrame(frameTimeNanos: Long) {
                        try {
                            val now = System.nanoTime()
                            val elapsedMs = (now - sample.start) / 1_000_000.0
                            check(elapsedMs < 4000 && target.rootView === decor && decor.hasWindowFocus())
                            if (elapsedMs < travelMs) dispatch(MotionEvent.ACTION_MOVE, from + (to - from) * (elapsedMs / travelMs).toFloat())
                            else if (elapsedMs < releaseMs) dispatch(MotionEvent.ACTION_MOVE, to)
                            else if (!up) { sample.releaseOffset = position(); dispatch(MotionEvent.ACTION_UP, to); up = true }
                            sample.largestGap = maxOf(sample.largestGap, now - prev); prev = now; sample.draws++
                            val offset = position()
                            if (offset != sample.last) {
                                if (sample.firstMove == 0L) sample.firstMove = System.nanoTime()
                                sample.moves++; sample.last = offset; idle = 0
                            } else if (up) idle++
                            if (up && idle >= 4 && (target !is RecyclerView || target.scrollState == RecyclerView.SCROLL_STATE_IDLE)) {
                                sample.end = System.nanoTime(); done.countDown()
                            } else choreographer.postFrameCallback(this)
                        } catch (e: Throwable) { failure = e; done.countDown() }
                    }
                })
            }
            check(done.await(5, TimeUnit.SECONDS))
            failure?.let { throw it }
            check(sample.firstMove > 0 && sample.end > sample.firstMove)
            return sample
        }
    }

    private fun <T : Any> await(label: String, capture: WindowCapture, body: () -> T?): T {
        val end = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < end) {
            capture.onMain(body)?.let { return it }
            SystemClock.sleep(16)
        }
        error("Timed out waiting for " + label)
    }
}

private fun noLiveActivity(context: android.content.Context) = InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        check(Stage.values().filter { it != Stage.DESTROYED }.all { stage ->
            monitor.getActivitiesInStage(stage).none { it.packageName == context.packageName }
        })
    }

@RunWith(AndroidJUnit4::class)
class ReaderTilePixelsRouteTest {
    private val ins = InstrumentationRegistry.getInstrumentation()

    @Test fun verifyOwnedReaderTilePixels() {
        val routes = ScrollRoutePerformanceTest()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(android.os.Build.VERSION.SDK_INT >= 29)
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-scroll-performance")
        check(args.getString("visualFixture") == "scroll-reader-pixels")
        check(args.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
        val context = ins.targetContext
        VisualFixtureAdapter.assertIsolatedPackage(context)
        noLiveActivity(context)
        val session = HomeOverviewVisualFixtures.seed(context)
        try {
            ReaderTileFixture.seed(session)
            IsolatedVisualDisplay.runIfRequested {
                val capture = WindowCapture(ins, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                val home = IsolatedVisualDisplay.startActivity(session.homeIntent()) as MessageHomeActivity
                val scroll = routes.reader(home, capture, ReaderTileFixture.subject, ReaderTileFixture.marker, 600)
                val web = capture.onMain {
                    val target = (scroll as ViewGroup).descendants.filterIsInstance<MessageWebView>()
                        .single { it.id == R.id.message_content && it.isShown && it.committedReaderDocumentUrl != null }
                    IsolatedVisualDisplay.beforeLocalInput(home, home.window.decorView)
                    scroll.scrollTo(0, scroll.height)
                    target
                }
                val sampler = ReaderTileSampler(home, scroll, web, capture, session)
                try {
                    sampler.calibrate()
                    for (direction in listOf(1, -1)) {
                        sampler.measure(direction) {
                            routes.dragReader(capture, home, scroll, direction)
                        }
                    }
                } finally { sampler.close() }
            }
        } finally {
            try { noLiveActivity(context) } finally { session.close() }
        }
    }
}
