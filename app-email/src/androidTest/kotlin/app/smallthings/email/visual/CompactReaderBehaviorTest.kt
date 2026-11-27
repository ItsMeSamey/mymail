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
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.ui.nativeui.NativeXmlButton
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.view.MessageWebView
import app.smallthings.email.legacy.ui.messageview.TouchInterceptView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class CompactReaderBehaviorTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val nextSubject = "Compact reader next message"
    private val nextSender = "neighbor@example.invalid"
    private val nextUid = "qa-compact-neighbor"
    private val nextBody = "Compact neighbor offline body."

    @Test fun compactReaderAndPendingSwipe() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-compact-reader")
        val id = checkNotNull(args.getString("visualFixture"))
        val multipartMode = if (id == "reader-compact-multipart-image-ltr") {
            checkNotNull(args.getString("readerMultipartSwipe")).also {
                check(it == "baseline-native" || it == "passive-handoff")
            }
        } else {
            null
        }
        val plainBranch = "Compact alternative plain branch marker."
        val externalImageNeighbor = multipartMode != null || id == "reader-compact-external-image-ltr"
        check(externalImageNeighbor || id in setOf("reader-compact-ltr", "reader-compact-rtl", "reader-compact-rtl-2x"))
        val imageGeometry = if (multipartMode != null) {
            "projected-equal"
        } else if (externalImageNeighbor) {
            checkNotNull(args.getString("readerExternalImageGeometry")).also {
                check(it == "baseline-shift" || it == "projected-equal")
            }
        } else {
            null
        }
        check(args.getString("visualSourceRevision")?.matches(Regex("[0-9a-f]{40}")) == true)
        val context = ins.targetContext
        fun noActivity() = ins.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            check(Stage.values().filter { it != Stage.DESTROYED }.none { stage ->
                monitor.getActivitiesInStage(stage).any { it.packageName == context.packageName }
            })
        }
        VisualFixtureAdapter.assertEmptyFixture(context)
        noActivity()
        val session = HomeOverviewVisualFixtures.seed(context, populateInbox = false)
        try {
            PerfMail.BLOCKEDIMAGE.seed(session)
            val folder = GlobalContext.get().get<BackendStorageFactory>().createBackendStorage(session.accountId).getFolder("inbox")
            session.assertOwnedAccountsOnly()
            check(folder.getMessageServerIds().toSet() == setOf(PerfMail.BLOCKEDIMAGE.uid))
            val html = "<html><body><p>$nextBody</p><img src='https://reader-action.invalid/neighbor.png' alt=''></body></html>"
            val content = when {
                multipartMode != null -> listOf(
                    "Content-Type: multipart/alternative; boundary=qa-compact-alternative", "",
                    "--qa-compact-alternative", "Content-Type: text/plain; charset=utf-8",
                    "Content-Transfer-Encoding: 7bit", "", plainBranch,
                    "--qa-compact-alternative", "Content-Type: text/html; charset=utf-8",
                    "Content-Transfer-Encoding: 7bit", "", html, "--qa-compact-alternative--", "",
                )
                externalImageNeighbor -> listOf("Content-Type: text/html; charset=utf-8", "", html)
                else -> listOf("Content-Type: text/plain; charset=utf-8", "", nextBody)
            }
            val raw = (listOf("From: $nextSender", "To: reader@example.invalid", "Subject: $nextSubject",
                "Date: Tue, 1 Jan 2030 11:00:00 +0000", "Message-ID: <compact-neighbor@example.invalid>",
                "MIME-Version: 1.0") + content)
                .joinToString("\r\n")
            val msg = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }.apply { uid = nextUid }
            runBlocking { folder.saveMessage(msg, MessageDownloadState.FULL) }
            val store = GlobalContext.get().get<LocalStoreProvider>().getInstance(session.accountId).getFolder("inbox")
            fun seen(uid: String) = checkNotNull(store.getMessage(uid)).isSet(Flag.SEEN)
            check(!seen(nextUid) && !seen(PerfMail.BLOCKEDIMAGE.uid))
            if (multipartMode != null) {
                val stored = checkNotNull(store.getSmallCachedHtmlForReader(nextUid)) {
                    "Fixture did not store a bounded, fully downloaded multipart alternative"
                }
                check(stored.isMimeType("multipart/alternative"))
            }
            IsolatedVisualDisplay.runIfRequested {
                check(IsolatedVisualDisplay.isActive())
                var swipeSparesDispatched = 0
                var spareResetsCommitted = 0
                if (multipartMode != null) ins.runOnMainSync {
                    ReaderOpenQaTrace.observeForQa { _, phase, _, _, _ ->
                        when (phase) {
                            "reader-idle-spare-dispatched" -> swipeSparesDispatched++
                            "spare-reset-committed" -> spareResetsCommitted++
                            else -> Unit
                        }
                    }
                }
                val c = WindowCapture(ins, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                val home = IsolatedVisualDisplay.startActivity(session.homeIntent()) as MessageHomeActivity
                val decor = home.window.decorView as ViewGroup
                val rtl = id.contains("-rtl")
                val direction = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                val prior = c.onMain {
                    IsolatedVisualDisplay.beforeLocalInput(home, decor)
                    if (id.endsWith("-2x")) check(home.resources.configuration.fontScale == 2f)
                    decor.layoutDirection.also { decor.layoutDirection = direction }
                }
                try {
                    session.assertOwnedAccountsOnly()
                    val list = await(c) { home.findViewById<ViewGroup>(R.id.message_list)?.takeIf(::visible) }
                    val row = await(c) {
                        (0 until list.childCount).map(list::getChildAt).filterIsInstance<ViewGroup>().firstOrNull { row ->
                            row.descendants.filterIsInstance<TextView>().any { visible(it) && it.text.toString().contains(PerfMail.BLOCKEDIMAGE.subject) }
                        }?.getChildAt(0)?.takeIf { visible(it) && it.isClickable }
                    }
                    c.onMain { IsolatedVisualDisplay.beforeLocalInput(home, decor); check(row.performClick()) }
                    fun pageWith(id: Int, text: String): ViewGroup? = decor.descendants.filterIsInstance<ViewGroup>().singleOrNull {
                        it.id == R.id.message_view && it.findViewById<TextView>(id)?.let { label ->
                            visible(label) && label.text.toString() == text
                        } == true
                    }
                    fun heading(sender: String): View? = home.findViewById<ViewGroup>(R.id.toolbar)?.descendants?.singleOrNull {
                        visible(it) && it.isClickable && it.contentDescription?.toString() == sender
                    }
                    var missing = emptyList<String>()
                    val first = await(c, onTimeout = { "Initial reader missing: ${missing.joinToString()}" }) {
                        val page = pageWith(R.id.subject, PerfMail.BLOCKEDIMAGE.subject)
                        val web = page?.findViewById<MessageWebView>(R.id.message_content)
                        val cover = page?.findViewById<View>(R.id.reader_pending_excerpt)
                        val consent = page?.findViewById<NativeXmlButton>(R.id.show_pictures)
                        val document = web?.committedReaderDocumentUrl
                        missing = buildList {
                            if (page == null) add("matchingSubjectPage")
                            if (!visible(web)) add("visibleWebView")
                            if (visible(cover)) add("retiredPendingCover")
                            if (web?.progress != 100) add("completeWebView")
                            if (document == null || web?.url != document) add("matchingReaderCommit")
                            if (web?.settings?.blockNetworkLoads != true) add("remoteLoadsBlocked")
                            // After commit the document CSP restricts images while the WebView permits local CID images.
                            if (web?.settings?.blockNetworkImage != false) add("localImagesEnabled")
                            if (!visible(consent)) add("visibleConsent")
                            if (consent?.isClickable != true) add("clickableConsent")
                            if (consent?.isEnabled != true) add("enabledConsent")
                            if (consent?.text?.toString() != home.getString(R.string.message_view_show_remote_images_action)) {
                                add("matchingConsentLabel")
                            }
                            if (heading("fixture@example.invalid") == null) add("matchingSenderHeading")
                        }
                        page.takeIf { missing.isEmpty() }
                    }
                    c.onMain {
                        val toolbar = home.findViewById<ViewGroup>(R.id.toolbar)
                        check(toolbar.layoutDirection == direction)
                        check(visible(checkNotNull(toolbar.findViewById<View>(R.id.delete))))
                        val overflow = home.getString(androidx.appcompat.R.string.abc_action_menu_overflow_description)
                        check(toolbar.descendants.any { visible(it) && it.contentDescription == overflow && it.isEnabled })
                        check(visible(checkNotNull(first.findViewById<View>(R.id.flagged))))
                        check(!visible(first.findViewById(R.id.menu_primary_action)) && !visible(first.findViewById(R.id.menu_overflow)))
                        val header = first.findViewById<ViewGroup>(R.id.header_container)
                        check(header.findViewById<View>(R.id.show_pictures) === first.findViewById<View>(R.id.show_pictures))
                    }
                    verifyBody(c, home, first, PerfMail.BLOCKEDIMAGE.text)
                    c.captureActivity(home, "$id-header")
                    val pager = c.onMain { checkNotNull(home.findViewById<ViewGroup>(R.id.message_viewpager)) }
                    val pages = c.onMain { pager.descendants.filterIsInstance<RecyclerView>().first() }
                    fun centerPosition(): Int? = pages.findChildViewUnder(pages.width / 2f, pages.height / 2f)
                        ?.let(pages::getChildAdapterPosition)
                    val destinationIsNext = c.onMain {
                        when (centerPosition()) {
                            0 -> true
                            1 -> false
                            else -> error("Expected one of the two seeded pages")
                        }
                    }
                    val pagerBounds = Rect()
                    val track = c.onMain {
                        IsolatedVisualDisplay.beforeLocalInput(home, decor)
                        check(pager.parent is TouchInterceptView && pager.rootView === decor)
                        check(pager.getGlobalVisibleRect(pagerBounds))
                        val web = checkNotNull(first.findViewById<WebView>(R.id.message_content))
                        check(generateSequence(web.parent) { it.parent }.any { it === pager })
                        Rect().also {
                            check(web.getGlobalVisibleRect(it) && it.intersect(pagerBounds))
                            check(it.width() >= pagerBounds.width() * .85f && it.height() > 0)
                        }
                    }
                    var down = 0L
                    fun touch(action: Int, fraction: Float) = c.onMain {
                        IsolatedVisualDisplay.beforeLocalInput(home, decor)
                        check(pager.isAttachedToWindow && pager.layoutDirection == direction &&
                            pager.rootView === decor && pager.windowToken === decor.windowToken &&
                            pager.parent is TouchInterceptView)
                        check(Rect().also { check(pager.getGlobalVisibleRect(it)) } == pagerBounds)
                        val reverse = if (destinationIsNext) rtl else !rtl
                        val x = track.left + (if (reverse) 1f - fraction else fraction) * track.width()
                        val y = track.exactCenterY()
                        check(pagerBounds.contains(x.toInt(), y.toInt()))
                        if (action == MotionEvent.ACTION_DOWN) {
                            down = SystemClock.uptimeMillis()
                            val web = checkNotNull(first.findViewById<WebView>(R.id.message_content))
                            check(Rect().also { check(web.getGlobalVisibleRect(it)) }.contains(x.toInt(), y.toInt()))
                        }
                        // Global visible rectangles are in decor coordinates. Preserve screen-space rawX/rawY
                        // for TouchInterceptView while dispatching the same event in the decor's local space.
                        val origin = IntArray(2).also(decor::getLocationOnScreen)
                        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                            x + origin[0], y + origin[1], 0)
                        try {
                            e.offsetLocation(-origin[0].toFloat(), -origin[1].toFloat())
                            e.source = InputDevice.SOURCE_TOUCHSCREEN
                            check(decor.dispatchTouchEvent(e))
                        } finally { e.recycle() }
                    }
                    fun moveBetween(start: Float, end: Float) {
                        for (step in 1..12) {
                            SystemClock.sleep(16)
                            touch(MotionEvent.ACTION_MOVE, start + (end - start) * step / 12)
                        }
                    }
                    fun consentOn(page: ViewGroup): ConsentWitness? {
                        val button = page.findViewById<View>(R.id.show_pictures)
                        if (button == null || !visible(button)) return null
                        val row = checkNotNull(page.findViewById<View>(R.id.extra_header_container))
                        return ConsentWitness(button, row.height, button.isEnabled, button.isClickable)
                    }
                    fun readPending(): PendingReader? {
                        val page = pageWith(R.id.subject, nextSubject) ?: return null
                        val header = page.findViewById<ViewGroup>(R.id.header_container)
                        val sender = header.findViewById<TextView>(R.id.from)
                        if (!visible(header) || !visible(sender) || sender.text.toString() != nextSender ||
                            heading("fixture@example.invalid") == null || heading(nextSender) != null
                        ) return null
                        val consent = if (externalImageNeighbor) consentOn(page) else null
                        val visibleRenderers = page.descendants.filterIsInstance<MessageWebView>().filter(::visible).toList()
                        if (multipartMode != null && visibleRenderers.size > 1) return null
                        val web = visibleRenderers.singleOrNull()
                        if (web != null) {
                            val document = web.committedReaderDocumentUrl
                            if (document == null || web.url != document || !web.settings.blockNetworkLoads) return null
                            if (multipartMode != null && (web.parent !== page.findViewById<View>(R.id.reader_body_slot) ||
                                    visible(page.findViewById(R.id.reader_pending_excerpt)))) return null
                            return PendingReader(page, readerGeometry(page, web), web, consent)
                        }
                        // Find the body text without depending on a resource absent from the baseline.
                        val preview = page.descendants.filterIsInstance<TextView>().singleOrNull {
                            visible(it) && (multipartMode == null || it.id == R.id.reader_pending_excerpt) &&
                                (it.text.toString() == nextBody ||
                                multipartMode != null && it.text.toString() == plainBranch)
                        } ?: return null
                        val coverBounds = Rect()
                        val viewportBounds = Rect()
                        val viewport = page.findViewById<View>(R.id.message_scrollview)
                        if (!preview.getGlobalVisibleRect(coverBounds) ||
                            !viewport.getGlobalVisibleRect(viewportBounds) ||
                            coverBounds.bottom != viewportBounds.bottom
                        ) return null
                        return PendingReader(page, readerGeometry(page, preview), null, consent)
                    }
                    fun readRequiredPending(): PendingReader? = readPending()?.takeIf { pending ->
                        if (multipartMode == null) return@takeIf true
                        val consent = pending.consent ?: return@takeIf false
                        if (consent.enabled || consent.clickable || consent.height <= 0) return@takeIf false
                        val web = pending.web
                        if (multipartMode == "baseline-native") web == null else web != null &&
                            !web.isFocusable && !web.isLongClickable &&
                            web.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    }
                    if (multipartMode != null) {
                        await(c, onTimeout = { "Production idle swipe spare did not dispatch before the gesture" }) {
                            true.takeIf { swipeSparesDispatched > 0 && pages.scrollState == RecyclerView.SCROLL_STATE_IDLE }
                        }
                    }
                    val heldAt = .144f
                    val cancelAt = .56f
                    val cancelled = if (multipartMode != null) {
                        val originPage = c.onMain { centerPosition() }
                        val resetsBefore = c.onMain { spareResetsCommitted }
                        touch(MotionEvent.ACTION_DOWN, .9f)
                        val witness = try {
                            moveBetween(.9f, heldAt)
                            val held = await(c, onTimeout = { "Multipart target did not expose the expected cancelled-drag body" },
                                read = ::readRequiredPending)
                            check(!seen(nextUid))
                            val document = held.web?.let { verifyBody(c, home, held.page, nextBody, it, plainBranch) }
                            // Return below the pager commit threshold while keeping the same target and pointer.
                            moveBetween(heldAt, cancelAt)
                            held to document
                        } finally {
                            touch(MotionEvent.ACTION_CANCEL, cancelAt)
                        }
                        await(c, onTimeout = { "Cancelled gesture did not restore the initial page and retire the passive lease" }) {
                            val web = witness.first.web
                            val retired = web == null || web.committedReaderDocumentUrl == null &&
                                web.parent !== witness.first.page.findViewById<View>(R.id.reader_body_slot) &&
                                spareResetsCommitted > resetsBefore
                            true.takeIf {
                                pages.scrollState == RecyclerView.SCROLL_STATE_IDLE && centerPosition() == originPage &&
                                    heading("fixture@example.invalid") != null && heading(nextSender) == null && retired
                            }
                        }
                        check(!seen(nextUid))
                        witness
                    } else null

                    touch(MotionEvent.ACTION_DOWN, .9f)
                    var released = false
                    var passiveDocument: String? = null
                    val pending: PendingReader
                    try {
                        moveBetween(.9f, heldAt)
                        val exposed = await(
                            c,
                            onTimeout = { "Neighbor did not expose its pending header, body and image-policy geometry" },
                            read = ::readRequiredPending,
                        )
                        if (multipartMode == "baseline-native") {
                            val holdDeadline = SystemClock.uptimeMillis() + 750
                            while (SystemClock.uptimeMillis() < holdDeadline) {
                                c.onMain { checkNotNull(readRequiredPending()) }
                                SystemClock.sleep(20)
                            }
                        }
                        check(!seen(nextUid))
                        c.captureActivity(home, "$id-loading-shell")
                        pending = c.onMain { checkNotNull(readRequiredPending()) }
                        check(pending.page === exposed.page && pending.geometry == exposed.geometry)
                        check(pending.consent == exposed.consent)
                        pending.web?.let { web ->
                            passiveDocument = verifyBody(c, home, pending.page, nextBody, web,
                                plainBranch.takeIf { multipartMode != null })
                        }
                        if (multipartMode == "passive-handoff") {
                            val (previous, document) = checkNotNull(cancelled)
                            check(pending.web === previous.web && passiveDocument != null && passiveDocument != document)
                        }
                        check(!seen(nextUid))
                        touch(MotionEvent.ACTION_UP, heldAt)
                        released = true
                    } finally {
                        if (!released) touch(MotionEvent.ACTION_CANCEL, heldAt)
                    }
                    val next = await(c) { pageWith(R.id.subject, nextSubject)?.takeIf {
                        val web = it.findViewById<MessageWebView>(R.id.message_content)
                        val document = web?.committedReaderDocumentUrl
                        val exclusive = multipartMode == null || it.descendants.filterIsInstance<MessageWebView>()
                            .singleOrNull(::visible) === web
                        web != null && document != null && visible(web) && web.url == document && web.progress == 100 &&
                            exclusive && web.contentHeight > 0 && heading(nextSender) != null &&
                            !visible(it.findViewById(R.id.reader_pending_excerpt))
                    } }
                    val activeDocument = verifyBody(c, home, next, nextBody, excludedMarker = plainBranch.takeIf { multipartMode != null })
                    val handoff = c.onMain {
                        val active = checkNotNull(next.findViewById<MessageWebView>(R.id.message_content))
                        when {
                            pending.web == null -> "native-excerpt"
                            pending.web !== active -> "different-renderer"
                            else -> {
                                check(active.committedReaderDocumentUrl == activeDocument && activeDocument != passiveDocument)
                                "same-renderer-fresh-document"
                            }
                        }
                    }
                    when (multipartMode) {
                        "passive-handoff" -> check(handoff == "same-renderer-fresh-document")
                        "baseline-native" -> check(handoff == "native-excerpt")
                    }
                    val (settled, selectedConsent) = c.onMain {
                        val web = checkNotNull(next.findViewById<MessageWebView>(R.id.message_content))
                        check(web.settings.blockNetworkLoads)
                        check(next === pending.page)
                        readerGeometry(next, web) to (if (externalImageNeighbor) consentOn(next) else null)
                    }
                    if (imageGeometry != null) {
                        assertExternalImageGeometry(
                            imageGeometry, pending, settled,
                            checkNotNull(selectedConsent) { "The selected reader did not show blocked-image consent" },
                        )
                    } else {
                        check(pending.geometry == settled) {
                            "Neighbor geometry changed at handoff. Pending=${pending.geometry} settled=$settled"
                        }
                    }
                    val deadline = SystemClock.uptimeMillis() + 3_000
                    while (!seen(nextUid) && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(20)
                    check(seen(nextUid))
                    c.onMain { IsolatedVisualDisplay.beforeLocalInput(home, decor); home.onBackPressedDispatcher.onBackPressed() }
                    await(c) { home.findViewById<ViewGroup>(R.id.message_list)?.takeIf {
                        visible(it) && heading(nextSender) == null && decor.hasWindowFocus() &&
                            it.descendants.filterIsInstance<TextView>().any { v -> visible(v) && v.text.toString().contains(nextSubject) }
                    } }
                    ins.sendStatus(0, Bundle().apply {
                        putString("compactReaderHandoff", handoff)
                        putString("compactReader", "selector=$id header=true pendingUnread=true settled=true geometry=$settled back=true")
                        if (multipartMode != null) putString("compactReaderMultipart", "mode=$multipartMode cancelledUnread=true " +
                            "sameTargetRetry=true htmlPartOnly=true imageConsentInertWhilePending=true handoff=$handoff")
                    })
                } finally { c.onMain { decor.layoutDirection = prior } }
            }
        } finally {
            try {
                if (multipartMode != null) ins.runOnMainSync { ReaderOpenQaTrace.observeForQa(null) }
                noActivity()
            } finally { session.close() }
        }
    }

    private data class PendingReader(
        val page: ViewGroup,
        val geometry: ReaderGeometry,
        val web: MessageWebView?,
        val consent: ConsentWitness?,
    )

    private data class ConsentWitness(val view: View, val height: Int, val enabled: Boolean, val clickable: Boolean)

    private data class ReaderGeometry(
        val header: Rect,
        val subject: Rect,
        val participants: Rect,
        val bodyLeft: Int,
        val bodyTop: Int,
        val bodyWidth: Int,
    )

    private fun assertExternalImageGeometry(
        mode: String,
        pending: PendingReader,
        selected: ReaderGeometry,
        consent: ConsentWitness,
    ) {
        val before = pending.geometry
        val bodyDelta = selected.bodyTop - before.bodyTop
        val headerDelta = selected.header.height() - before.header.height()
        ins.sendStatus(0, Bundle().apply {
            putString("readerExternalImageGeometry", mode)
            putBoolean("pendingImageConsent", pending.consent != null)
            putInt("pendingBodyTopPx", before.bodyTop)
            putInt("selectedBodyTopPx", selected.bodyTop)
            putInt("bodyDeltaPx", bodyDelta)
            putInt("headerDeltaPx", headerDelta)
            putInt("selectedConsentHeightPx", consent.height)
        })
        check(consent.height > 0 && consent.enabled && consent.clickable)
        if (mode == "baseline-shift") {
            check(pending.consent == null && bodyDelta == consent.height && headerDelta == consent.height)
            val selectedWithoutConsent = selected.copy(
                header = Rect(selected.header).apply { bottom -= consent.height },
                bodyTop = selected.bodyTop - consent.height,
            )
            check(before == selectedWithoutConsent) {
                "Additional geometry changed beyond the consent row. Pending=$before selected=$selected"
            }
        } else {
            val prepared = checkNotNull(pending.consent) { "Pending image consent did not appear in the held swipe" }
            check(prepared.view === consent.view && prepared.height == consent.height && !prepared.enabled && !prepared.clickable)
            check(before == selected) { "Neighbor geometry changed at handoff. Pending=$before selected=$selected" }
        }
    }

    private fun readerGeometry(page: ViewGroup, body: View): ReaderGeometry {
        fun bounds(view: View) = Rect(0, 0, view.width, view.height).also {
            page.offsetDescendantRectToMyCoords(view, it)
        }
        val bodyBounds = bounds(body)
        return ReaderGeometry(
            header = bounds(page.findViewById(R.id.header_container)),
            subject = bounds(page.findViewById(R.id.subject)),
            participants = bounds(page.findViewById(R.id.participants_container)),
            bodyLeft = bodyBounds.left,
            bodyTop = bodyBounds.top,
            bodyWidth = bodyBounds.width(),
        )
    }

    private fun verifyBody(
        c: WindowCapture,
        home: MessageHomeActivity,
        page: View,
        marker: String,
        expectedWebView: MessageWebView? = null,
        excludedMarker: String? = null,
    ): String {
        fun ownsWeb(view: MessageWebView) =
            generateSequence(view as View) { it.parent as? View }.any { it === page }

        val (web, document) = c.onMain {
            IsolatedVisualDisplay.checkActivity(home)
            val web = expectedWebView ?: checkNotNull(page.findViewById<MessageWebView>(R.id.message_content))
            check(ownsWeb(web))
            val document = checkNotNull(web.committedReaderDocumentUrl)
            check(web.url == document && document.startsWith("about:blank?email-reader="))
            web to document
        }
        fun find(text: String): Int {
            val done = CountDownLatch(1)
            var matches = 0
            c.onMain {
                check(ownsWeb(web) && web.committedReaderDocumentUrl == document)
                web.setFindListener { _, count, finished ->
                    if (finished) { matches = count; done.countDown() }
                }
                web.findAllAsync(text)
            }
            try {
                check(done.await(5, TimeUnit.SECONDS))
                return matches
            } finally {
                c.onMain { web.setFindListener(null); web.clearMatches() }
            }
        }
        check(find(marker) > 0) { "Expected body marker missing: $marker" }
        if (excludedMarker != null) check(find(excludedMarker) == 0) { "Unexpected MIME branch: $excludedMarker" }
        c.onMain {
            IsolatedVisualDisplay.checkActivity(home)
            check(home.window.decorView.hasWindowFocus() && visible(web) && web.url == document &&
                web.committedReaderDocumentUrl == document && ownsWeb(web))
        }
        return document
    }

    private fun visible(view: View?) = view != null && view.isShown && view.isAttachedToWindow && view.getGlobalVisibleRect(Rect())

    private fun <T : Any> await(
        c: WindowCapture,
        onTimeout: () -> String = { "Compact reader fixture condition did not settle" },
        read: () -> T?,
    ): T {
        val end = SystemClock.uptimeMillis() + 10_000
        do {
            c.onMain(read)?.let { return it }
            SystemClock.sleep(20)
        } while (SystemClock.uptimeMillis() < end)
        error(onTimeout())
    }
}
