package app.smallthings.email.readerbenchmark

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
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.ui.R
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.koin.core.context.GlobalContext
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The workload is seeded with a locally readable MIME body in the owned account's real local store. */
internal enum class PerfMail(val subject: String, val text: String, val uid: String) {
    PLAIN("Localpart of email address exceeds 64 characters", "You should still be able to read this message.", "07-localpart-exceeds-length-limit"),
    HTML("Small offline HTML", "V6 small HTML marker", "08-small-html");

    fun seed(session: HomeOverviewVisualFixtures.Session) {
        if (this == PLAIN) return
        session.assertOwnedAccountsOnly()
        val additionalParagraphs = 2
        val html = buildString {
            append("<html><body><p>").append(text).append("</p>")
            repeat(additionalParagraphs) { index ->
                append("<p><strong>Section ").append(index).append("</strong> ")
                append("A cached synthetic paragraph with a complete sentence and an <em>emphasized passage</em>.</p>")
            }
            append("</body></html>")
        }
        val mime = listOf("From: fixture@example.invalid", "To: preview@example.invalid", "Subject: " + subject,
            "Date: Tue, 1 Jan 2030 12:00:00 +0000", "Message-ID: <" + uid + "@example.invalid>",
            "MIME-Version: 1.0", "Content-Type: text/html; charset=utf-8", "", html).joinToString("\r\n")
        val folder = GlobalContext.get().get<BackendStorageFactory>().createBackendStorage(session.accountId).getFolder("inbox")
        check(uid !in folder.getMessageServerIds())
        val message = mime.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }.apply { this.uid = this@PerfMail.uid }
        val state = MessageDownloadState.FULL
        runBlocking { folder.saveMessage(message, state) }
        check(uid in folder.getMessageServerIds())
        ReaderBenchmarkRuntime.instrumentation.sendStatus(0, Bundle().apply {
            putString("emailPerfSeed", JSONObject().put("case", name).put("mimeBytes", mime.encodeToByteArray().size)
                .put("paragraphs", 1 + additionalParagraphs)
                .put("storedInboxMessages", folder.getMessageServerIds().size).toString())
        })
    }
}

internal object PerformanceReaderFixture {
    private fun visible(view: View) = view.isAttachedToWindow && view.isShown && view.width > 0 && view.height > 0 &&
        generateSequence(view) { it.parent as? View }.all { it.alpha > .001f } && view.getGlobalVisibleRect(Rect())

    private fun settled(view: View) = visible(view) && generateSequence(view) { it.parent as? View }.all {
        it.alpha > .99f && kotlin.math.abs(it.translationX) < 1f && kotlin.math.abs(it.translationY) < 1f && it.animation?.hasEnded() != false
    }

    private fun row(home: MessageHomeActivity, mail: PerfMail): View? {
        val list = home.findViewById<RecyclerView>(R.id.message_list) ?: return null
        if (!visible(list) || list.isComputingLayout || list.isAnimating) return null
        return (0 until list.childCount).map(list::getChildAt).filterIsInstance<ViewGroup>().firstOrNull { item ->
            item.descendants.filterIsInstance<TextView>().any { visible(it) && it.text.toString().contains(mail.subject) }
        }?.getChildAt(0)?.takeIf { visible(it) && it.isClickable }
    }

    fun measure(home: MessageHomeActivity, session: HomeOverviewVisualFixtures.Session, mail: PerfMail,
        capture: WindowCapture, frames: PerfWindowFrames, timing: ReaderOpenTiming) {
        val decor = home.window.decorView
        check(android.os.Build.VERSION.SDK_INT >= 29)
        var previousWeb: WeakReference<WebView>? = null
        repeat(3) { pass ->
            session.assertOwnedAccountsOnly()
            fun inputRow() = row(home, mail)
            val rowDeadline = SystemClock.uptimeMillis() + 12_000
            while (capture.onMain { inputRow() == null || !decor.hasWindowFocus() }) {
                check(SystemClock.uptimeMillis() < rowDeadline) { "Selected synthetic row did not become visible" }
                SystemClock.sleep(16)
            }
            val done = CountDownLatch(1)
            var start = 0L
            var finishTouch: ((Boolean) -> Unit)? = null
            var downUptime = 0L
            var upStarted = 0L
            var clickReturned = 0L
            var pagerCount = 0
            var firstHeader = 0L
            var attachedWeb = 0L
            var found = 0L
            var verified = 0L
            var verifiedWeb: WeakReference<WebView>? = null
            lateinit var instanceComparison: String
            var end = 0L
            var observing = true
            var findOwner: WebView? = null
            var verifiedDocument: Any? = null
            var measurementFailure: Throwable? = null
            fun matchingPage(): ViewGroup? {
                val container = home.findViewById<ViewGroup>(R.id.message_view_container)
                return container?.descendants?.filterIsInstance<ViewGroup>()?.firstOrNull {
                    it.id == R.id.message_view && it.findViewById<TextView>(R.id.subject)?.let { title ->
                        visible(title) && title.text.toString() == mail.subject
                    } == true
                }
            }
            fun exposedWeb(page: ViewGroup?): WebView? {
                val slot = page?.findViewById<ViewGroup>(R.id.reader_body_slot) ?: return null
                val animator = slot.findViewById<View>(R.id.message_layout_animator) ?: return null
                // Both the pending cover and a passive renderer are siblings layered above the animator.
                for (index in 0 until slot.childCount) {
                    val child = slot.getChildAt(index)
                    if (child !== animator && child.visibility == View.VISIBLE) return null
                }
                return animator.findViewById<WebView>(R.id.message_content)?.takeIf(::visible)
            }
            try {
                capture.onMain {
                    val target = checkNotNull(inputRow())
                    IsolatedVisualDisplay.beforeLocalInput(home, decor)
                    timing.begin(decor) { exposedWeb(matchingPage()) }
                    fun documentMatches(web: WebView, document: Any?) =
                        exposedWeb(matchingPage()) === web && document != null && timing.submittedDocument(web) === document
                    fun observe() {
                        if (!observing || System.nanoTime() - start > 15_000_000_000L || end > 0L) return
                        val page = matchingPage()
                        if (page != null && firstHeader == 0L) {
                            firstHeader = System.nanoTime()
                            val pager = home.findViewById<ViewGroup>(R.id.message_viewpager)
                            pagerCount = (pager?.getChildAt(0) as? RecyclerView)?.adapter?.itemCount ?: 0
                        }
                        val web = page?.findViewById<WebView>(R.id.message_content)
                        if (web != null && web.isAttachedToWindow && attachedWeb == 0L) attachedWeb = System.nanoTime()
                        val document = if (web != null) timing.submittedDocument(web) else null
                        if (web == null || exposedWeb(page) !== web || web.contentHeight <= 0 ||
                            document == null
                        ) {
                            decor.postOnAnimation { observe() }
                        } else if (verifiedWeb?.get() === web && verifiedDocument === document) {
                            if (settled(web)) {
                                end = System.nanoTime()
                                val previous = previousWeb?.get()
                                instanceComparison = when {
                                    previousWeb == null -> "no-prior-observation"
                                    previous === web -> "same-instance"
                                    previous == null -> "previous-reference-cleared"
                                    else -> "different-instance"
                                }
                                previousWeb = verifiedWeb
                                done.countDown()
                            } else decor.postOnAnimation { observe() }
                        } else {
                            findOwner = web
                            web.setFindListener finding@{ _, count, complete ->
                                if (observing && findOwner === web && complete) {
                                    findOwner = null
                                    web.setFindListener(null)
                                    if (!documentMatches(web, document)) {
                                        decor.postOnAnimation { observe() }
                                        return@finding
                                    }
                                    web.clearMatches()
                                    timing.mark(if (count == 0) "find-no-match" else "find-matching-complete")
                                    if (count == 0) decor.postOnAnimation { observe() }
                                    else {
                                        found = System.nanoTime()
                                        web.postVisualStateCallback(pass.toLong(), object : WebView.VisualStateCallback() {
                                            override fun onComplete(id: Long) {
                                                web.postOnAnimation {
                                                    if (observing && visible(web) && documentMatches(web, document)) {
                                                        verified = System.nanoTime()
                                                        verifiedWeb = WeakReference(web)
                                                        verifiedDocument = document
                                                    }
                                                    observe()
                                                }
                                            }
                                        })
                                    }
                                }
                            }
                            timing.mark("find-issued")
                            web.findAllAsync(mail.text)
                        }
                    }
                    check(target.rootView === decor)
                    val origin = IntArray(2).also(decor::getLocationOnScreen)
                    val location = IntArray(2).also(target::getLocationOnScreen)
                    val local = Rect()
                    check(target.getLocalVisibleRect(local))
                    val x = location[0] - origin[0] + local.exactCenterX()
                    val y = location[1] - origin[1] + local.exactCenterY()
                    check(x >= 0 && x < decor.width && y >= 0 && y < decor.height)
                    downUptime = SystemClock.uptimeMillis()
                    fun dispatch(action: Int) {
                        val event = MotionEvent.obtain(downUptime, SystemClock.uptimeMillis(), action, x, y, 0)
                        try {
                            event.source = InputDevice.SOURCE_TOUCHSCREEN
                            check(decor.dispatchTouchEvent(event))
                        } finally {
                            event.recycle()
                        }
                    }
                    start = System.nanoTime()
                    dispatch(MotionEvent.ACTION_DOWN)
                    finishTouch = { cancel ->
                        IsolatedVisualDisplay.beforeLocalInput(home, decor)
                        check(home.window.decorView === decor && decor.isAttachedToWindow)
                        if (cancel) {
                            dispatch(MotionEvent.ACTION_CANCEL)
                        } else {
                            check(target === inputRow() && target.rootView === decor && matchingPage() == null)
                            check(target.getLocalVisibleRect(local))
                            target.getLocationOnScreen(location)
                            decor.getLocationOnScreen(origin)
                            check(local.contains((x + origin[0] - location[0]).toInt(),
                                (y + origin[1] - location[1]).toInt()))
                            timing.armSelectionDispatch()
                            upStarted = System.nanoTime()
                            dispatch(MotionEvent.ACTION_UP)
                            clickReturned = System.nanoTime()
                            finishTouch = null
                            // Clear behind the click that View may enqueue from UP.
                            check(decor.post { timing.endSelectionDispatch() })
                            decor.postOnAnimation { observe() }
                        }
                    }
                }
                // Instrumentation thread only. The owned window can draw and process DOWN.
                try {
                    val remaining = downUptime + 80L - SystemClock.uptimeMillis()
                    if (remaining > 0) Thread.sleep(remaining)
                    capture.onMain { checkNotNull(finishTouch)(false) }
                } finally {
                    capture.onMain { finishTouch?.invoke(true) }
                }
                check(done.await(16, TimeUnit.SECONDS)) { "Synthetic body did not match and reach a drawable frame: " + mail.name }
            } catch (failure: Throwable) {
                measurementFailure = failure
                throw failure
            } finally {
                try {
                    capture.onMain {
                        observing = false
                        try {
                            findOwner?.setFindListener(null)
                        } finally {
                            findOwner = null
                            timing.end()
                        }
                    }
                    if (start > 0L) timing.report(pass + 1, start, end.takeIf { it != 0L } ?: System.nanoTime())
                } catch (cleanup: Throwable) {
                    val failure = measurementFailure ?: throw cleanup
                    failure.addSuppressed(cleanup)
                }
            }
            ReaderBenchmarkRuntime.instrumentation.sendStatus(0, Bundle().apply {
                putString("emailPerfMailbox", JSONObject().put("case", mail.name).put("pass", pass + 1)
                    .put("timingCohort", "touch-down-open")
                    .put("readerPages", pagerCount).put("webViewInstanceVsPreviousPass", instanceComparison).toString())
            })
            frames.report("reader-touch-down-" + mail.name.lowercase(), pass + 1, start, verified, end,
                buildMap {
                    put("upDispatchStartMs", upStarted)
                    put("upDispatchReturnMs", clickReturned)
                    put("headerMs", firstHeader)
                    put("webAttachedUnderMatchingHeaderMs", attachedWeb)
                    put("exactBodyFoundMs", found)
                    put("verifiedDrawableBodyMs", verified)
                    put("settledBodyMs", end)
                })
            val back = capture.onMain {
                IsolatedVisualDisplay.beforeLocalInput(home, decor)
                System.nanoTime().also {
                    home.onBackPressedDispatcher.onBackPressed()
                }
            }
            val until = SystemClock.uptimeMillis() + 8_000
            while (capture.onMain { row(home, mail)?.let(::settled) != true || !decor.hasWindowFocus() }) {
                check(SystemClock.uptimeMillis() < until)
                SystemClock.sleep(8)
            }
            val returned = System.nanoTime()
            frames.report("reader-pop-" + mail.name.lowercase(), pass + 1, back, returned, returned)
        }
        // A separately labelled warm local read, after all UI observations. No remote source is involved.
        val dbStart = System.nanoTime()
        val message = MessagingController.getInstance().loadMessage(session.accountId, session.inboxFolderId, mail.uid)
        check(message.subject == mail.subject)
        ReaderBenchmarkRuntime.instrumentation.sendStatus(0, Bundle().apply {
            putString("emailPerfLocalRead", JSONObject().put("case", mail.name)
                .put("fullCachedMessageLoadMs", (System.nanoTime() - dbStart) / 1_000_000.0).put("remoteFetchesRequired", 0).toString())
        })
    }
}
