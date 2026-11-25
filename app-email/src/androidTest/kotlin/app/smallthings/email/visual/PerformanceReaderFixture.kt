package app.smallthings.email.visual

import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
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

/** The workload is saved as a complete MIME message in the owned account's real local store. */
internal enum class PerfMail(val subject: String, val text: String, val uid: String) {
    PLAIN("Localpart of email address exceeds 64 characters", "You should still be able to read this message.", "07-localpart-exceeds-length-limit"),
    HTML("Small offline HTML", "V6 small HTML marker", "08-small-html"),
    CID("Inline image attachment", "Inline image using a cid: URI to reference an attached image:", "06-inline-image-attachment"),
    LARGE("Long offline HTML", "V6 long HTML marker", "09-large-html"),
    MANY("Many-row reader target", "Many-row small body marker", "qa-pager-target");

    fun seed(session: HomeOverviewVisualFixtures.Session) {
        if (this != HTML && this != LARGE && this != MANY) return
        session.assertOwnedAccountsOnly()
        val html = buildString {
            append("<html><body><p>").append(text).append("</p>")
            repeat(if (this@PerfMail == LARGE) 1200 else 2) { index ->
                append("<p><strong>Section ").append(index).append("</strong> ")
                append("A cached synthetic paragraph with a complete sentence and an <em>emphasized passage</em>.</p>")
            }
            append("</body></html>")
        }
        val mime = listOf("From: fixture@example.invalid", "To: preview@example.invalid", "Subject: " + subject,
            "Date: Tue, 1 Jan 2030 12:00:00 +0000", "Message-ID: <" + uid + "@example.invalid>",
            "MIME-Version: 1.0", "Content-Type: text/html; charset=utf-8", "", html).joinToString("\r\n")
        val folder = GlobalContext.get().get<BackendStorageFactory>().createBackendStorage(session.accountId).getFolder("inbox")
        if (this == MANY) seedMailboxNeighbors(folder)
        check(uid !in folder.getMessageServerIds())
        val message = mime.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }.apply { this.uid = this@PerfMail.uid }
        runBlocking { folder.saveMessage(message, MessageDownloadState.FULL) }
        check(uid in folder.getMessageServerIds())
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("emailPerfSeed", JSONObject().put("case", name).put("mimeBytes", mime.encodeToByteArray().size)
                .put("paragraphs", if (this@PerfMail == LARGE) 1201 else 3)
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
        capture: WindowCapture, frames: PerfWindowFrames) {
        val decor = home.window.decorView
        var previousWeb: WeakReference<WebView>? = null
        repeat(3) { pass ->
            session.assertOwnedAccountsOnly()
            val rowDeadline = SystemClock.uptimeMillis() + 12_000
            while (capture.onMain { row(home, mail) == null || !decor.hasWindowFocus() }) {
                check(SystemClock.uptimeMillis() < rowDeadline) { "Selected synthetic row did not become visible" }
                SystemClock.sleep(16)
            }
            val done = CountDownLatch(1)
            var start = 0L
            var clickReturned = 0L
            var pagerCount = 0
            var firstHeader = 0L
            var attachedWeb = 0L
            var found = 0L
            var verified = 0L
            var verifiedWeb: WeakReference<WebView>? = null
            lateinit var instanceComparison: String
            var end = 0L
            capture.onMain {
                val target = checkNotNull(row(home, mail))
                IsolatedVisualDisplay.beforeLocalInput(home, decor)
                start = System.nanoTime()
                fun observe() {
                    if (System.nanoTime() - start > 15_000_000_000L || end > 0L) return
                    val container = home.findViewById<ViewGroup>(R.id.message_view_container)
                    val page = container?.descendants?.filterIsInstance<ViewGroup>()?.firstOrNull {
                        it.id == R.id.message_view && it.findViewById<TextView>(R.id.subject)?.let { title ->
                            visible(title) && title.text.toString() == mail.subject
                        } == true
                    }
                    if (page != null && firstHeader == 0L) {
                        firstHeader = System.nanoTime()
                        val pager = home.findViewById<ViewGroup>(R.id.message_viewpager)
                        pagerCount = (pager?.getChildAt(0) as? RecyclerView)?.adapter?.itemCount ?: 0
                    }
                    val web = page?.findViewById<WebView>(R.id.message_content)
                    if (web != null && web.isAttachedToWindow && attachedWeb == 0L) attachedWeb = System.nanoTime()
                    if (web == null || !visible(web) || web.contentHeight <= 0) {
                        decor.postOnAnimation { observe() }
                    } else if (verifiedWeb?.get() === web) {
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
                        web.setFindListener { _, count, complete ->
                            if (complete) {
                                web.setFindListener(null)
                                web.clearMatches()
                                if (count == 0) decor.postOnAnimation { observe() }
                                else {
                                    found = System.nanoTime()
                                    web.postVisualStateCallback(pass.toLong(), object : WebView.VisualStateCallback() {
                                        override fun onComplete(id: Long) {
                                            web.postOnAnimation {
                                                if (visible(web)) {
                                                    verified = System.nanoTime()
                                                    verifiedWeb = WeakReference(web)
                                                }
                                                observe()
                                            }
                                        }
                                    })
                                }
                            }
                        }
                        web.findAllAsync(mail.text)
                    }
                }
                check(target.performClick())
                clickReturned = System.nanoTime()
                decor.postOnAnimation { observe() }
            }
            check(done.await(16, TimeUnit.SECONDS)) { "Synthetic body did not match and reach a drawable frame: " + mail.name }
            if (mail == PerfMail.MANY) {
                check(pagerCount > MANY_MAILBOX_NEIGHBORS) { "Large-mailbox reader mounted only " + pagerCount + " pages" }
            }
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putString("emailPerfMailbox", JSONObject().put("case", mail.name).put("pass", pass + 1)
                    .put("readerPages", pagerCount).put("webViewInstanceVsPreviousPass", instanceComparison).toString())
            })
            frames.report("reader-" + mail.name.lowercase(), pass + 1, start, verified, end,
                mapOf("clickHandlerReturnMs" to clickReturned, "headerMs" to firstHeader, "webAttachedUnderMatchingHeaderMs" to attachedWeb,
                    "exactBodyFoundMs" to found, "verifiedDrawableBodyMs" to verified, "settledBodyMs" to end))
            val back = capture.onMain {
                IsolatedVisualDisplay.beforeLocalInput(home, decor)
                System.nanoTime().also { home.onBackPressedDispatcher.onBackPressed() }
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
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("emailPerfLocalRead", JSONObject().put("case", mail.name)
                .put("fullCachedMessageLoadMs", (System.nanoTime() - dbStart) / 1_000_000.0).put("remoteFetchesRequired", 0).toString())
        })
    }
}
