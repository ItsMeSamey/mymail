package app.smallthings.email.visual

import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.core.view.descendants
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.ui.R
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ReaderAlternativeFormatTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun switchStoredAlternativeAndRestoreHtml() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-reader-format")
        check(args.getString("visualFixture") == "reader-alternative-format")
        check(args.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
        val context = instrumentation.targetContext
        VisualFixtureAdapter.assertIsolatedPackage(context)
        val session = HomeOverviewVisualFixtures.seed(context)
        try {
            val subject = "Owned multipart format example"
            val htmlText = "HTML branch cobalt marker"
            val plainText = "Plain branch ochre marker"
            val uid = "08-qa-alternative"
            val raw = listOf("From: example@example.invalid", "To: reader@example.invalid", "Subject: " + subject,
                "Date: Tue, 1 Jan 2030 12:00:00 +0000", "Message-ID: <" + uid + "@example.invalid>",
                "MIME-Version: 1.0", "Content-Type: multipart/alternative; boundary=qa-alternative", "",
                "--qa-alternative", "Content-Type: text/plain; charset=utf-8", "", plainText,
                "--qa-alternative", "Content-Type: text/html; charset=utf-8", "", "<p><strong>" + htmlText + "</strong></p>",
                "--qa-alternative--", "").joinToString("\r\n")
            val folder = GlobalContext.get().get<BackendStorageFactory>().createBackendStorage(session.accountId).getFolder("inbox")
            check(uid !in folder.getMessageServerIds())
            val message = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }.apply { this.uid = uid }
            runBlocking { folder.saveMessage(message, MessageDownloadState.FULL) }
            check(uid in folder.getMessageServerIds())
            IsolatedVisualDisplay.runIfRequested {
                val capture = WindowCapture(instrumentation, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                val home = IsolatedVisualDisplay.startActivity(session.homeIntent()) as MessageHomeActivity
                val decor = home.window.decorView
                fun visible(view: View) = view.isShown && view.isAttachedToWindow && view.getGlobalVisibleRect(Rect())
                val selectedRow = await("actual message row", capture) {
                    val list = home.findViewById<RecyclerView>(R.id.message_list) ?: return@await null
                    (0 until list.childCount).map { list.getChildAt(it) }.filterIsInstance<ViewGroup>()
                        .firstOrNull { row -> row.descendants.filterIsInstance<TextView>().any { it.text.toString().contains(subject) } }
                        ?.getChildAt(0)?.takeIf { it.isClickable && visible(it) && decor.hasWindowFocus() }
                }
                capture.onMain { IsolatedVisualDisplay.beforeLocalInput(home, decor); check(selectedRow.performClick()) }
                fun body(): WebView? {
                    val container = home.findViewById<ViewGroup>(R.id.message_view_container) ?: return null
                    val page = container.descendants.filterIsInstance<ViewGroup>().firstOrNull { it.id == R.id.message_view &&
                        it.findViewById<TextView>(R.id.subject)?.text?.toString() == subject } ?: return null
                    return page.findViewById<WebView>(R.id.message_content)?.takeIf { visible(it) && it.contentHeight > 0 }
                }
                fun expect(wanted: String, absent: String) {
                    val deadline = SystemClock.uptimeMillis() + 12_000
                    while (SystemClock.uptimeMillis() < deadline) {
                        val web = await("WebView under selected synthetic subject", capture) { body() }
                        if (find(web, wanted, capture) && !find(web, absent, capture) && capture.onMain { body() === web }) return
                        SystemClock.sleep(20)
                    }
                    error("Expected alternative MIME part was not exclusively rendered: " + wanted)
                }
                fun choose(id: Int) {
                    val toolbar = await("enabled reader format action", capture) {
                        home.findViewById<Toolbar>(R.id.toolbar)?.takeIf { bar ->
                            bar.menu.findItem(id)?.let { it.isVisible && it.isEnabled } == true && decor.hasWindowFocus()
                        }
                    }
                    // Dispatch the retained action through the same Menu API invoked by the native toolbar.
                    capture.onMain { IsolatedVisualDisplay.beforeLocalInput(home, decor); check(toolbar.menu.performIdentifierAction(id, 0)) }
                }
                expect(htmlText, plainText)
                choose(R.id.set_format_plain)
                expect(plainText, htmlText)
                choose(R.id.set_format_html)
                expect(htmlText, plainText)
                session.assertOwnedAccountsOnly()
                instrumentation.sendStatus(0, Bundle().apply { putString("emailAlternativeFormat", "html,plain,html;opposite-part-absent") })
            }
        } finally { session.close() }
    }

    private fun find(web: WebView, text: String, capture: WindowCapture): Boolean {
        val done = CountDownLatch(1)
        var matched = false
        capture.onMain {
            web.setFindListener { _, count, finished -> if (finished) {
                web.setFindListener(null)
                web.clearMatches()
                matched = count > 0
                done.countDown()
            } }
            web.findAllAsync(text)
        }
        check(done.await(3, TimeUnit.SECONDS))
        return matched
    }

    private fun <T : Any> await(label: String, capture: WindowCapture, predicate: () -> T?): T {
        val deadline = SystemClock.uptimeMillis() + 12_000
        while (SystemClock.uptimeMillis() < deadline) {
            capture.onMain(predicate)?.let { return it }
            SystemClock.sleep(16)
        }
        error("Timed out waiting for " + label)
    }
}
