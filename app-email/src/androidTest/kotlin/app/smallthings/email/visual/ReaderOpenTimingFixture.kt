package app.smallthings.email.visual

import android.graphics.Rect
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.ui.R
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Measures only the real row-to-reader path on a populated, offline visual inbox. */
internal object ReaderOpenTimingFixture {
    private const val SUBJECT = "Localpart of email address exceeds 64 characters"
    private const val BODY = "You should still be able to read this message."

    fun measure(home: MessageHomeActivity, session: HomeOverviewVisualFixtures.Session, capture: WindowCapture) {
        val decor = home.window.decorView
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        for (index in 0 until 3) {
            session.assertOwnedAccountsOnly()
            waitFor { capture.onMain { row(home) != null && decor.hasWindowFocus() } }
            val ready = CountDownLatch(1)
            val timeout = SystemClock.uptimeMillis() + 10_000
            var subjectMillis = -1L
            var bodyMillis = -1L
            capture.onMain {
                val target = checkNotNull(row(home))
                IsolatedVisualDisplay.beforeLocalInput(home, decor)
                val started = SystemClock.uptimeMillis()
                fun observe() {
                    if (SystemClock.uptimeMillis() >= timeout) return
                    val container = home.findViewById<ViewGroup>(R.id.message_view_container)
                    val page = container?.descendants?.filterIsInstance<ViewGroup>()?.firstOrNull {
                        it.id == R.id.message_view &&
                            it.findViewById<TextView>(R.id.subject)?.let { label ->
                                label.text.toString() == SUBJECT && visible(label)
                            } == true
                    }
                    if (page != null && subjectMillis < 0) subjectMillis = SystemClock.uptimeMillis() - started
                    val web = page?.findViewById<WebView>(R.id.message_content)
                    if (web == null || !visible(web) || web.contentHeight <= 0) {
                        decor.postOnAnimation { observe() }
                        return
                    }
                    web.setFindListener { _, count, done ->
                        if (done) {
                            web.setFindListener(null)
                            web.clearMatches()
                            if (count == 0) {
                                decor.postOnAnimation { observe() }
                            } else {
                                // Fence the exact body and its cleared search highlight. This includes
                                // findAllAsync and compositor verification time in both builds.
                                web.postVisualStateCallback(index.toLong(), object : WebView.VisualStateCallback() {
                                    override fun onComplete(requestId: Long) {
                                        web.postOnAnimation {
                                            if (visible(web) && web.contentHeight > 0) {
                                                bodyMillis = SystemClock.uptimeMillis() - started
                                                ready.countDown()
                                            } else {
                                                observe()
                                            }
                                        }
                                    }
                                })
                            }
                        }
                    }
                    web.findAllAsync(BODY)
                }
                check(target.performClick())
                decor.postOnAnimation { observe() }
            }
            check(ready.await(11, TimeUnit.SECONDS)) { "Selected message body did not become drawable." }
            instrumentation.sendStatus(0, Bundle().apply {
                putString("visualReaderOpen", "pid=${Process.myPid()} open=${index + 1} " +
                    "clickToVisibleSubjectMs=$subjectMillis clickToDrawableBodyMs=$bodyMillis bodyConfirmed=true")
            })
            if (index < 2) capture.onMain {
                IsolatedVisualDisplay.beforeLocalInput(home, decor)
                home.onBackPressedDispatcher.onBackPressed()
            }
        }
    }

    private fun row(home: MessageHomeActivity): View? {
        val inbox = home.findViewById<RecyclerView>(R.id.message_list) ?: return null
        if (!visible(inbox) || inbox.isComputingLayout || inbox.isAnimating) return null
        val holder = (0 until inbox.childCount).map(inbox::getChildAt).filterIsInstance<ViewGroup>().singleOrNull {
            it.descendants.filterIsInstance<TextView>().any { label ->
                visible(label) && label.text.toString().contains(SUBJECT)
            }
        }
        return holder?.getChildAt(0)?.takeIf { visible(it) && it.isClickable }
    }

    private fun visible(view: View) = view.isShown && view.isAttachedToWindow && view.width > 0 &&
        view.height > 0 && generateSequence(view) { it.parent as? View }.all {
            it.alpha > 0f && it.animation?.hasEnded() != false
        } &&
        view.getGlobalVisibleRect(Rect())

    private fun waitFor(predicate: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 12_000
        while (!predicate()) {
            check(SystemClock.uptimeMillis() < end) { "Synthetic inbox row did not return." }
            SystemClock.sleep(20)
        }
    }
}
