package app.smallthings.email.visual

import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.ui.nativeui.NativeXmlButton
import app.smallthings.email.legacy.backend.api.BackendFolder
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

private const val MANY_MAILBOX_NEIGHBORS = 512

/** The workload is seeded with a locally readable MIME body in the owned account's real local store. */
internal enum class PerfMail(val subject: String, val text: String, val uid: String) {
    PLAIN("Localpart of email address exceeds 64 characters", "You should still be able to read this message.", "07-localpart-exceeds-length-limit"),
    HTML("Small offline HTML", "V6 small HTML marker", "08-small-html"),
    CID("Inline image attachment", "Inline image using a cid: URI to reference an attached image:", "06-inline-image-attachment"),
    LARGE("Long offline HTML", "V6 long HTML marker", "09-large-html"),
    PARTIAL("Owned partial reader action", "Locally stored partial body marker", "qa-partial-action"),
    BLOCKEDIMAGE("Owned blocked image action", "Blocked external image body marker", "qa-image-action"),
    BACK_A("Back scenario first row", "First local body for back timing.", "qa-back-a"),
    BACK_B("Back scenario predicted neighbor", "Unopened neighbor for back timing.", "qa-back-b"),
    BACK_C("Back scenario different row", "Different selected body for back timing.", "qa-back-c"),
    MANY("Many-row reader target", "Many-row small body marker", "qa-pager-target");

    companion object {
        val backRows = listOf(BACK_A, BACK_B, BACK_C)
    }

    val measuresAction: Boolean get() = this == PARTIAL || this == BLOCKEDIMAGE

    fun seed(session: HomeOverviewVisualFixtures.Session) {
        if (this == PLAIN || this == CID) return
        session.assertOwnedAccountsOnly()
        val additionalParagraphs = when {
            measuresAction -> 0
            this == LARGE -> 1200
            else -> 2
        }
        val html = buildString {
            append("<html><body><p>").append(text).append("</p>")
            repeat(additionalParagraphs) { index ->
                append("<p><strong>Section ").append(index).append("</strong> ")
                append("A cached synthetic paragraph with a complete sentence and an <em>emphasized passage</em>.</p>")
            }
            if (this@PerfMail == BLOCKEDIMAGE) append("<img src=\"https://reader-action.invalid/sentinel.png\" alt=\"\">")
            append("</body></html>")
        }
        val mime = listOf("From: fixture@example.invalid", "To: preview@example.invalid", "Subject: " + subject,
            "Date: Tue, 1 Jan 2030 12:00:00 +0000", "Message-ID: <" + uid + "@example.invalid>",
            "MIME-Version: 1.0", "Content-Type: text/html; charset=utf-8", "", html).joinToString("\r\n")
        val folder = GlobalContext.get().get<BackendStorageFactory>().createBackendStorage(session.accountId).getFolder("inbox")
        if (this == MANY) seedMailboxNeighbors(folder)
        check(uid !in folder.getMessageServerIds())
        val message = mime.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }.apply { this.uid = this@PerfMail.uid }
        val state = if (this == PARTIAL) MessageDownloadState.PARTIAL else MessageDownloadState.FULL
        if (measuresAction) {
            val account = GlobalContext.get().get<LegacyAccountManager>().findById(session.accountId)
            check(account?.showPictures == ShowPictures.NEVER)
        }
        runBlocking { folder.saveMessage(message, state) }
        check(uid in folder.getMessageServerIds())
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("emailPerfSeed", JSONObject().put("case", name).put("mimeBytes", mime.encodeToByteArray().size)
                .put("paragraphs", 1 + additionalParagraphs)
                .apply { if (measuresAction) put("storedState", state.name).put("imagePolicy", "NEVER") }
                .put("storedInboxMessages", folder.getMessageServerIds().size).toString())
        })
    }

    private fun seedMailboxNeighbors(folder: BackendFolder) {
        val prefix = "qa-pager-sibling-"
        check(folder.getMessageServerIds().none { it.startsWith(prefix) })
        runBlocking {
            repeat(MANY_MAILBOX_NEIGHBORS) { index ->
                val uid = prefix + index
                val raw = listOf(
                    "From: fixture@example.invalid", "To: preview@example.invalid", "Subject: Pager sibling " + index,
                    "Date: Mon, 1 Jan 2024 09:00:00 +0000", "Message-ID: <" + uid + "@example.invalid>",
                    "MIME-Version: 1.0", "Content-Type: text/plain; charset=utf-8", "", "Synthetic mailbox row.",
                ).joinToString("\r\n")
                val message = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }.apply { this.uid = uid }
                folder.saveMessage(message, MessageDownloadState.FULL)
            }
        }
        check(folder.getMessageServerIds().count { it.startsWith(prefix) } == MANY_MAILBOX_NEIGHBORS)
    }
}

internal object PerformanceReaderFixture {
    private data class ActionResources(val downloadRemainderId: Int, val labelId: Int)

    private fun visible(view: View) = view.isAttachedToWindow && view.isShown && view.width > 0 && view.height > 0 &&
        generateSequence(view) { it.parent as? View }.all { it.alpha > .001f } && view.getGlobalVisibleRect(Rect())

    private fun settled(view: View) = visible(view) && generateSequence(view) { it.parent as? View }.all {
        it.alpha > .99f && kotlin.math.abs(it.translationX) < 1f && kotlin.math.abs(it.translationY) < 1f && it.animation?.hasEnded() != false
    }

    /** Inspect the original control without focusing or activating it. The eager baseline can have a hidden sibling. */
    private fun readyAction(page: ViewGroup, mail: PerfMail, resources: ActionResources): NativeXmlButton? {
        val partial = mail == PerfMail.PARTIAL
        val other = page.findViewById<View>(if (partial) R.id.show_pictures else resources.downloadRemainderId)
        if (other != null && visible(other)) return null
        val button = page.findViewById<NativeXmlButton>(if (partial) resources.downloadRemainderId else R.id.show_pictures)
            ?: return null
        if (!visible(button) || !button.isEnabled || !button.hasOnClickListeners()) return null
        if (button.text.toString() != page.resources.getString(resources.labelId)) return null
        val node = button.createAccessibilityNodeInfo() ?: return null
        return try {
            button.takeIf { node.isEnabled && node.isVisibleToUser && node.isFocusable && node.isClickable &&
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK } }
        } finally {
            @Suppress("DEPRECATION")
            node.recycle()
        }
    }

    private fun row(home: MessageHomeActivity, mail: PerfMail): View? {
        val list = home.findViewById<RecyclerView>(R.id.message_list) ?: return null
        if (!visible(list) || list.isComputingLayout || list.isAnimating) return null
        return (0 until list.childCount).map(list::getChildAt).filterIsInstance<ViewGroup>().firstOrNull { item ->
            item.descendants.filterIsInstance<TextView>().any { visible(it) && it.text.toString().contains(mail.subject) }
        }?.getChildAt(0)?.takeIf { visible(it) && it.isClickable }
    }

    fun measure(home: MessageHomeActivity, session: HomeOverviewVisualFixtures.Session, mail: PerfMail,
        capture: WindowCapture, frames: PerfWindowFrames, timing: ReaderOpenTiming? = null, artSamples: SettingsArtMethodSamples? = null) {
        val decor = home.window.decorView
        if (timing != null) check(android.os.Build.VERSION.SDK_INT >= 29)
        val actionResources = if (mail.measuresAction) capture.onMain {
            // Resolve the optimized target's entries before measuring any reader work.
            fun targetResource(type: String, name: String): Int =
                home.resources.getIdentifier(name, type, home.packageName).also {
                    check(it != 0) { "Missing target resource $type/$name" }
                }
            val label = if (mail == PerfMail.PARTIAL) {
                "message_view_download_remainder"
            } else {
                "message_view_show_remote_images_action"
            }
            ActionResources(targetResource("id", "download_remainder"), targetResource("string", label))
        } else null
        timing?.awaitRequestedReadiness()
        var previousWeb: WeakReference<WebView>? = null
        val backDifferent = timing?.backDifferent
        val routeMail = mail
        val passes = if (backDifferent != null) listOf(PerfMail.BACK_A, PerfMail.BACK_C)
            else List(if (artSamples == null) 3 else 1) { routeMail }
        var backResult: JSONObject? = null
        var deferredPopReport: (() -> Unit)? = null
        passes.forEachIndexed { pass, mail ->
            session.assertOwnedAccountsOnly()
            fun inputRow(): View? {
                val target = row(home, mail) ?: return null
                if (backDifferent != null && pass == 1) {
                    // A's outgoing reader can be above the inbox during Back. Keep the first unobstructed touch.
                    val outgoing = home.findViewById<View>(R.id.message_view_container)
                    val blocked = Rect()
                    val hit = Rect()
                    if (outgoing != null && visible(outgoing) && outgoing.getGlobalVisibleRect(blocked) &&
                        target.getGlobalVisibleRect(hit) && blocked.contains(hit.centerX(), hit.centerY())) return null
                }
                return target
            }
            val rowDeadline = SystemClock.uptimeMillis() + 12_000
            while (capture.onMain { inputRow() == null || !decor.hasWindowFocus() }) {
                check(SystemClock.uptimeMillis() < rowDeadline) { "Selected synthetic row did not become visible" }
                SystemClock.sleep(16)
            }
            val done = CountDownLatch(1)
            val profileEndpoint = if (artSamples?.preHome == true) CountDownLatch(1) else null
            var firstProfileDocument: Any? = null
            var firstProfileReady = 0L
            var start = 0L
            var finishTouch: ((Boolean) -> Unit)? = null
            var downUptime = 0L
            var upStarted = 0L
            val rowTouch = timing?.usesRowTouch == true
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
            val actionObserved = actionResources?.let { CountDownLatch(1) }
            var actionReady = 0L
            var firstAction: NativeXmlButton? = null
            var actionPreDraw: ViewTreeObserver.OnPreDrawListener? = null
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
                if (artSamples != null && !artSamples.preHome) artSamples.begin(SettingsArtMethodSamples.Opening.READER)
                capture.onMain {
                    val target = checkNotNull(inputRow())
                    if (backDifferent != null && pass == 0) {
                        val list = checkNotNull(home.findViewById<RecyclerView>(R.id.message_list))
                        check(PerfMail.backRows.map { item ->
                            list.getChildAdapterPosition(checkNotNull(row(home, item)).parent as View)
                        } == listOf(0, 1, 2))
                    }
                    IsolatedVisualDisplay.beforeLocalInput(home, decor)
                    if (!rowTouch) start = System.nanoTime()
                    timing?.begin(decor) { exposedWeb(matchingPage()) }
                    if (actionObserved != null) {
                        val resources = checkNotNull(actionResources)
                        actionPreDraw = ViewTreeObserver.OnPreDrawListener {
                            if (firstAction == null && decor.hasWindowFocus()) {
                                val action = matchingPage()?.let { readyAction(it, mail, resources) }
                                if (action != null) {
                                    firstAction = action
                                    actionReady = System.nanoTime()
                                    actionObserved.countDown()
                                }
                            }
                            true
                        }.also { decor.viewTreeObserver.addOnPreDrawListener(it) }
                    }
                    fun documentMatches(web: WebView, document: Any?) =
                        exposedWeb(matchingPage()) === web && (timing == null || (document != null && timing.submittedDocument(web) === document))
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
                        val document = if (web != null) timing?.submittedDocument(web) else null
                        if (web == null || exposedWeb(page) !== web || web.contentHeight <= 0 ||
                            (timing != null && document == null)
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
                                    timing?.mark(if (count == 0) "find-no-match" else "find-matching-complete")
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
                                                        if (profileEndpoint != null && firstProfileDocument == null) {
                                                            firstProfileDocument = checkNotNull(document)
                                                            firstProfileReady = verified
                                                            profileEndpoint.countDown()
                                                        }
                                                    }
                                                    observe()
                                                }
                                            }
                                        })
                                    }
                                }
                            }
                            timing?.mark("find-issued")
                            web.findAllAsync(mail.text)
                        }
                    }
                    if (rowTouch) {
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
                        if (backDifferent != null && pass == 1) backDifferent.onDown(decor, start)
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
                                checkNotNull(timing).armSelectionDispatch()
                                upStarted = System.nanoTime()
                                dispatch(MotionEvent.ACTION_UP)
                                clickReturned = System.nanoTime()
                                finishTouch = null
                                // Clear behind the click that View may enqueue from UP.
                                check(decor.post { timing.endSelectionDispatch() })
                                decor.postOnAnimation { observe() }
                            }
                        }
                    } else {
                        try {
                            check(target.performClick())
                        } finally {
                            timing?.endSelectionDispatch()
                        }
                        clickReturned = System.nanoTime()
                        decor.postOnAnimation { observe() }
                    }
                }
                if (rowTouch) {
                    // Instrumentation thread only. The owned window can draw and process DOWN.
                    try {
                        val remaining = downUptime + 80L - SystemClock.uptimeMillis()
                        if (remaining > 0) Thread.sleep(remaining)
                        capture.onMain { checkNotNull(finishTouch)(false) }
                    } finally {
                        capture.onMain { finishTouch?.invoke(true) }
                    }
                }
                if (profileEndpoint != null) {
                    check(profileEndpoint.await(5, TimeUnit.SECONDS)) { "Pre-Home profile missed the owned exact drawable body" }
                    checkNotNull(artSamples).finish(start, firstProfileReady, firstProfileReady)
                }
                check(done.await(16, TimeUnit.SECONDS)) { "Synthetic body did not match and reach a drawable frame: " + mail.name }
                if (profileEndpoint != null) capture.onMain {
                    val web = checkNotNull(verifiedWeb?.get())
                    check(verifiedDocument === firstProfileDocument && checkNotNull(timing).submittedDocument(web) === firstProfileDocument)
                }
                if (actionObserved != null) {
                    // Preserve the existing body endpoint even if the action becomes ready later.
                    check(actionObserved.await(3, TimeUnit.SECONDS)) { "Conditional reader action did not become ready" }
                    capture.onMain {
                        val page = checkNotNull(matchingPage())
                        val web = checkNotNull(verifiedWeb?.get())
                        check(page.findViewById<WebView>(R.id.message_content) === web)
                        check(verifiedDocument != null && checkNotNull(timing).submittedDocument(web) === verifiedDocument)
                        val action = readyAction(page, mail, checkNotNull(actionResources))
                        check(actionReady >= start && checkNotNull(firstAction) === action)
                        check(web.settings.blockNetworkLoads)
                    }
                }
                if (artSamples != null && !artSamples.preHome) artSamples.finish(start, end, verified)
            } catch (failure: Throwable) {
                measurementFailure = failure
                throw failure
            } finally {
                try {
                    if (timing != null || measurementFailure != null) {
                        capture.onMain {
                            observing = false
                            actionPreDraw?.let { if (decor.viewTreeObserver.isAlive) decor.viewTreeObserver.removeOnPreDrawListener(it) }
                            try {
                                findOwner?.setFindListener(null)
                            } finally {
                                findOwner = null
                                timing?.end()
                            }
                        }
                    }
                    if (start > 0L) timing?.report(pass + 1, start, end.takeIf { it != 0L } ?: System.nanoTime(), firstProfileReady, artSamples)
                } catch (cleanup: Throwable) {
                    val failure = measurementFailure ?: throw cleanup
                    failure.addSuppressed(cleanup)
                }
            }
            if (mail == PerfMail.MANY) {
                check(pagerCount > MANY_MAILBOX_NEIGHBORS) { "Large-mailbox reader mounted only " + pagerCount + " pages" }
            }
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putString("emailPerfMailbox", JSONObject().put("case", mail.name).put("pass", pass + 1)
                    .apply { if (rowTouch) put("timingCohort", if (backDifferent == null) "touch-down-open" else BackDifferentTiming.COHORT) }
                    .put("readerPages", pagerCount).put("webViewInstanceVsPreviousPass", instanceComparison)
                    .apply { if (artSamples != null) put("timingCohort", artSamples.readerCohort).put("baselineComparable", false) }.toString())
            })
            frames.report((if (rowTouch) "reader-touch-down-" else "reader-") + mail.name.lowercase(), pass + 1, start, verified, end,
                buildMap {
                    if (rowTouch) {
                        put("upDispatchStartMs", upStarted)
                        put("upDispatchReturnMs", clickReturned)
                    } else put("clickHandlerReturnMs", clickReturned)
                    put("headerMs", firstHeader)
                    put("webAttachedUnderMatchingHeaderMs", attachedWeb)
                    put("exactBodyFoundMs", found)
                    put("verifiedDrawableBodyMs", verified)
                    put("settledBodyMs", end)
                    if (actionObserved != null) put("firstActionReadyPreDrawMs", actionReady)
                })
            if (backDifferent != null && pass == 1) {
                backResult = capture.onMain { backDifferent.result(upStarted, verified, checkNotNull(verifiedWeb?.get())) }
                deferredPopReport?.invoke()
            }
            val back = capture.onMain {
                IsolatedVisualDisplay.beforeLocalInput(home, decor)
                if (backDifferent != null && pass == 0) backDifferent.watchBeforeBack(home, checkNotNull(verifiedWeb?.get()))
                System.nanoTime().also {
                    if (backDifferent != null && pass == 0) backDifferent.back = it
                    home.onBackPressedDispatcher.onBackPressed()
                }
            }
            if (backDifferent != null && pass == 0) {
                // Let the next DOWN use the first admissible exact row. Flush FrameMetrics after C.
                deferredPopReport = { frames.report("reader-back-a-to-c-down", 1, back, backDifferent.down, backDifferent.down) }
                return@forEachIndexed
            }
            val until = SystemClock.uptimeMillis() + 8_000
            while (capture.onMain { row(home, mail)?.let(::settled) != true || !decor.hasWindowFocus() }) {
                check(SystemClock.uptimeMillis() < until)
                SystemClock.sleep(8)
            }
            val returned = System.nanoTime()
            frames.report("reader-pop-" + mail.name.lowercase(), pass + 1, back, returned, returned)
        }
        if (backDifferent != null) {
            BackDifferentTiming.verifyFlags(session)
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putString("emailBackDifferentTiming", checkNotNull(backResult)
                    .put("ASeen", true).put("BSeen", false).put("CSeen", true).toString())
            })
            return
        }
        // A separately labelled warm local read, after all UI observations. No remote source is involved.
        val dbStart = System.nanoTime()
        val message = MessagingController.getInstance().loadMessage(session.accountId, session.inboxFolderId, mail.uid)
        check(message.subject == mail.subject)
        if (mail.measuresAction) {
            check(message.isSet(Flag.X_DOWNLOADED_PARTIAL) == (mail == PerfMail.PARTIAL))
            check(message.isSet(Flag.X_DOWNLOADED_FULL) == (mail == PerfMail.BLOCKEDIMAGE))
        }
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("emailPerfLocalRead", JSONObject().put("case", mail.name)
                .put("fullCachedMessageLoadMs", (System.nanoTime() - dbStart) / 1_000_000.0).put("remoteFetchesRequired", 0)
                .apply { if (artSamples != null) put("timingCohort", artSamples.readerCohort).put("baselineComparable", false) }.toString())
        })
    }
}
