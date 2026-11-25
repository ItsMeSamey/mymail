package app.smallthings.email.visual

import android.animation.ValueAnimator
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.webkit.WebView
import android.widget.TextView
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.core.ui.navigation.NativeRouteMotion
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.ui.R
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Compares two production entrance recipes on the same loaded reader. No second mail load participates. */
@RunWith(AndroidJUnit4::class)
class ReaderSlideComparisonTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun compareForwardMotionOnRenderedReader() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-reader-motion")
        check(args.getString("visualFixture") == "reader-slide-ab")
        check(args.getString("visualSourceRevision")?.matches(Regex("[0-9a-f]{40}")) == true)
        VisualFixtureAdapter.assertIsolatedPackage(context)
        fun noActivity() = instrumentation.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            check(Stage.values().filter { it != Stage.DESTROYED }.all { stage ->
                monitor.getActivitiesInStage(stage).none { it.packageName == context.packageName }
            })
        }
        noActivity()
        val session = HomeOverviewVisualFixtures.seed(context)
        try {
            IsolatedVisualDisplay.runIfRequested {
                val capture = WindowCapture(instrumentation, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                PerfWindowFrames(capture).use { metrics ->
                    val home = IsolatedVisualDisplay.startActivity(session.homeIntent()) as MessageHomeActivity
                    val row = await("plain synthetic inbox row") { capture.onMain {
                        val list = home.findViewById<RecyclerView>(R.id.message_list) ?: return@onMain null
                        if (!list.hasWindowFocus() || list.isComputingLayout || list.isAnimating) return@onMain null
                        list.children.filterIsInstance<ViewGroup>().firstOrNull { item ->
                            item.descendants.filterIsInstance<TextView>().any {
                                it.isShown && it.text.toString().contains(PerfMail.PLAIN.subject)
                            }
                        }?.getChildAt(0)?.takeIf { it.isShown && it.isClickable }
                    } }
                    capture.onMain {
                        IsolatedVisualDisplay.beforeLocalInput(home, home.window.decorView)
                        check(row.performClick())
                    }
                    val body = await("settled synthetic subject and body") { capture.onMain {
                        val pane = home.findViewById<ViewGroup>(R.id.message_view_container)
                        if (!pane.isShown || pane.alpha != 1f || pane.translationX != 0f) return@onMain null
                        pane.descendants.filterIsInstance<ViewGroup>().firstOrNull { page ->
                            page.id == R.id.message_view && page.isShown &&
                                page.findViewById<TextView>(R.id.subject)?.text?.toString() == PerfMail.PLAIN.subject
                        }?.findViewById<WebView>(R.id.message_content)?.takeIf {
                            it.isShown && it.width > 0 && it.contentHeight > 0 && it.progress == 100
                        }
                    } }
                    verifyDocument(body, capture)
                    val pane = capture.onMain { home.findViewById<ViewGroup>(R.id.message_view_container) }
                    val observed = mutableSetOf<Boolean>()
                    val order = listOf(false, true, true, false, true, false, false, true)
                    val initialScale = animatorScale()
                    check(initialScale > 0f)
                    order.forEachIndexed { index, brief ->
                        check(initialScale == animatorScale())
                        capture.onMain {
                            IsolatedVisualDisplay.checkActivity(home)
                            check(body.isAttachedToWindow && body.isShown && body.progress == 100 &&
                                generateSequence<View>(body) { it.parent as? View }.any { it === pane })
                        }
                        val result = measure(pane, brief, capture)
                        if (result.middleCommits > 0) observed += brief
                        val route = if (brief) "slide-brief" else "slide-standard"
                        metrics.report(route, index + 1, result.start, result.firstDraw, result.settledCommit)
                        instrumentation.sendStatus(0, Bundle().apply {
                            putString("emailSlideAB", JSONObject().put("recipe", route).put("order", index + 1)
                                .put("animatorScale", initialScale).put("travelDp", result.travelDp.toDouble())
                                .put("firstDrawToSettledCommitMs", (result.settledCommit - result.firstDraw) / 1e6)
                                .put("minimumObservedAlpha", result.minAlpha.toDouble())
                                .put("middleFrameCommits", result.middleCommits).toString())
                        })
                    }
                    check(initialScale == animatorScale() && observed.size == 2) { "Both recipes must present intermediate frames" }
                }
            }
        } finally {
            noActivity()
            session.close()
        }
    }

    private fun animatorScale() = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)

    private fun verifyDocument(body: WebView, capture: WindowCapture) {
        val ready = CountDownLatch(1)
        var found = false
        try {
            capture.onMain {
                body.setFindListener { _, count, done ->
                    if (done) {
                        found = count > 0
                        body.setFindListener(null)
                        body.clearMatches()
                        body.postVisualStateCallback(1L, object : WebView.VisualStateCallback() {
                            override fun onComplete(requestId: Long) { ready.countDown() }
                        })
                    }
                }
                body.findAllAsync(PerfMail.PLAIN.text)
            }
            check(ready.await(12, TimeUnit.SECONDS) && found) { "Stored body did not reach a drawable frame" }
        } finally {
            capture.onMain { body.setFindListener(null) }
        }
    }

    private class Result {
        var start = 0L
        var firstDraw = 0L
        var settledCommit = 0L
        var middleCommits = 0
        var travelDp = 0f
        var minAlpha = 1f
    }

    private fun measure(pane: View, brief: Boolean, capture: WindowCapture): Result {
        val result = Result()
        val done = CountDownLatch(1)
        val motion = NativeRouteMotion()
        var startX = 0f
        val sampler = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (result.firstDraw == 0L) result.firstDraw = System.nanoTime()
                val alpha = pane.alpha
                val travel = abs(pane.translationX)
                result.minAlpha = minOf(result.minAlpha, alpha)
                val remaining = pane.translationX / startX
                if (remaining > 0f && remaining < 1f) {
                    pane.viewTreeObserver.registerFrameCommitCallback { result.middleCommits++ }
                }
                if (alpha == 1f && travel == 0f) {
                    pane.viewTreeObserver.removeOnPreDrawListener(this)
                    pane.viewTreeObserver.registerFrameCommitCallback {
                        result.settledCommit = System.nanoTime()
                        done.countDown()
                    }
                }
                return true
            }
        }
        try {
            capture.onMain {
                check(pane.isHardwareAccelerated && pane.hasWindowFocus() && pane.alpha == 1f && pane.translationX == 0f)
                check(ValueAnimator.areAnimatorsEnabled())
                pane.viewTreeObserver.addOnPreDrawListener(sampler)
                result.start = System.nanoTime()
                if (brief) motion.enterReader(pane, pane.layoutDirection)
                else motion.enter(pane, forward = true, layoutDirection = pane.layoutDirection)
                startX = pane.translationX
                result.minAlpha = pane.alpha
                result.travelDp = abs(startX) / pane.resources.displayMetrics.density
                check(abs(result.travelDp - (if (brief) 12f else 32f)) < .01f)
            }
            check(done.await(5, TimeUnit.SECONDS)) { "Reader entrance never presented its settled frame" }
            check(result.minAlpha == 1f) { "The loaded reader faded during its entrance." }
        } finally {
            capture.onMain {
                if (pane.viewTreeObserver.isAlive) pane.viewTreeObserver.removeOnPreDrawListener(sampler)
                motion.finish()
            }
        }
        return result
    }

    private fun <T : Any> await(description: String, read: () -> T?): T {
        val deadline = SystemClock.uptimeMillis() + 15_000
        do {
            read()?.let { return it }
            SystemClock.sleep(16)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Timed out waiting for " + description)
    }
}
