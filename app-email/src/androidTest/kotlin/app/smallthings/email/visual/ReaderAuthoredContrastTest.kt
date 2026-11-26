package app.smallthings.email.visual

import android.content.res.Configuration
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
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
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.ui.R
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ReaderAuthoredContrastTest {
    private val ins = InstrumentationRegistry.getInstrumentation()

    @Test fun captureAuthoredTableInRequestedTheme() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-reader-contrast")
        check(args.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
        val id = checkNotNull(args.getString("visualFixture"))
        val variant = AuthoredVariant.fromArgument(args.getString("visualAuthoredVariant"))
        val captureId = if (variant == AuthoredVariant.HEX) id else "$id-${variant.argument}"
        val theme = when (id) { "reader-authored-dark" -> AppTheme.DARK; "reader-authored-light" -> AppTheme.LIGHT; else -> error("Unrecognized theme") }
        val context = ins.targetContext
        VisualFixtureAdapter.assertIsolatedPackage(context)
        val session = HomeOverviewVisualFixtures.seed(context)
        val koin = GlobalContext.get()
        val settings = koin.get<DisplayCoreSettingsPreferenceManager>()
        val original = settings.getConfig().appTheme
        try {
            settings.save(settings.getConfig().copy(appTheme = theme))
            check(settings.getConfig().appTheme == theme)
            val subject = "Owned authored color test"
            val uid = "08-authored-contrast"
            val implicit = "Implicit sample"
            val explicit = "Explicit sample"
            // The colored cells mark each row's raster bounds, independent of font metrics.
            val head = variant.head.takeIf(String::isNotEmpty)?.let { "<head>$it</head>" }.orEmpty()
            val legacyPaint = if (variant.paint == "#ffffff") " bgcolor='#ffffff'" else ""
            val html = "<html>$head<body><table width='100%' cellpadding='8' cellspacing='0' border='0'>" +
                "<tr><td$legacyPaint style='background-color:${variant.paint}' height='48'><b>" + implicit +
                "</b></td><td width='14%' bgcolor='#ff00ff' style='background-color:#ff00ff'>&nbsp;</td></tr>" +
                "<tr><td bgcolor='#253749' style='background-color:#253749;color:#ffffff' height='48'><font color='#ffffff'><b>" + explicit +
                "</b></font></td><td bgcolor='#00c8c8' style='background-color:#00c8c8'>&nbsp;</td></tr></table></body></html>"
            val raw = listOf("From: author@example.invalid", "To: reader@example.invalid", "Subject: " + subject,
                "Date: Tue, 1 Jan 2030 12:03:00 +0000", "Message-ID: <authored@example.invalid>",
                "MIME-Version: 1.0", "Content-Type: text/html; charset=utf-8", "", html).joinToString("\r\n")
            val folder = koin.get<BackendStorageFactory>().createBackendStorage(session.accountId).getFolder("inbox")
            check(uid !in folder.getMessageServerIds())
            val message = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }.apply { this.uid = uid }
            runBlocking { folder.saveMessage(message, MessageDownloadState.FULL) }
            check(uid in folder.getMessageServerIds())
            IsolatedVisualDisplay.runIfRequested {
                val c = WindowCapture(ins, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                val launched = IsolatedVisualDisplay.startActivity(session.homeIntent())
                val night = if (theme == AppTheme.DARK) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                val home = await("focused reader host with app theme applied", c) {
                    ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<MessageHomeActivity>()
                        .singleOrNull { it.taskId == launched.taskId && it.window.decorView.hasWindowFocus() &&
                            (it.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == night }
                }
                val row = await("authored message in inbox", c) {
                    val list = home.findViewById<RecyclerView>(R.id.message_list) ?: return@await null
                    (0 until list.childCount).map(list::getChildAt).filterIsInstance<ViewGroup>().firstOrNull { group ->
                        group.descendants.filterIsInstance<TextView>().any { t -> t.text.toString().contains(subject) }
                    }?.getChildAt(0)?.takeIf { it.isShown && it.isClickable }
                }
                c.onMain { IsolatedVisualDisplay.beforeLocalInput(home, home.window.decorView); check(row.performClick()) }
                val web = await("known authored document", c) {
                    val group = home.findViewById<ViewGroup>(R.id.message_view_container) ?: return@await null
                    group.descendants.filterIsInstance<ViewGroup>().firstOrNull { v -> v.id == R.id.message_view &&
                        v.findViewById<TextView>(R.id.subject)?.text?.toString() == subject }?.findViewById<WebView>(R.id.message_content)
                        ?.takeIf { it.isShown && it.contentHeight > 0 && it.getGlobalVisibleRect(Rect()) }
                }
                for (text in listOf(implicit, explicit)) {
                    var matched = false
                    val end = SystemClock.uptimeMillis() + 10_000
                    while (!matched && SystemClock.uptimeMillis() < end) {
                        val complete = CountDownLatch(1)
                        c.onMain { web.setFindListener { _, count, done -> if (done) {
                            web.setFindListener(null); web.clearMatches(); matched = count > 0; complete.countDown()
                        } }; web.findAllAsync(text) }
                        check(complete.await(3, TimeUnit.SECONDS))
                    }
                    check(matched)
                }
                // Finish a query with no hits so the Chromium find compositor retires its highlight.
                val cleared = CountDownLatch(1)
                var remainingMatches = -1
                c.onMain {
                    web.setFindListener { _, count, done ->
                        if (done) {
                            remainingMatches = count
                            web.setFindListener(null)
                            web.clearMatches()
                            cleared.countDown()
                        }
                    }
                    web.findAllAsync("Absent visual test marker 976b")
                }
                check(cleared.await(3, TimeUnit.SECONDS) && remainingMatches == 0)
                val fence = CountDownLatch(1)
                c.onMain { web.postVisualStateCallback(1, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) { web.postOnAnimation { fence.countDown() } }
                }) }
                check(fence.await(3, TimeUnit.SECONDS))
                SystemClock.sleep(320)
                val png = c.captureActivity(home, captureId)
                val bounds = c.onMain {
                    val xy = IntArray(2).also(web::getLocationInWindow)
                    val base = IntArray(2).also(home.window.decorView::getLocationInWindow)
                    Rect(xy[0] - base[0], xy[1] - base[1], xy[0] - base[0] + web.width, xy[1] - base[1] + web.height)
                }
                ins.sendStatus(0, Bundle().apply { putString("emailAuthoredContrast", JSONObject().put("mode", theme.name).put("variant", variant.argument)
                    .put("webLeft", bounds.left).put("webTop", bounds.top).put("webRight", bounds.right).put("webBottom", bounds.bottom)
                    .put("bothBranchesFound", true).put("png", png.name).toString()) })
            }
        } finally {
            settings.save(settings.getConfig().copy(appTheme = original))
            check(settings.getConfig().appTheme == original)
            session.close()
        }
    }

    private enum class AuthoredVariant(val argument: String, val paint: String, val head: String = "") {
        HEX("hex", "#ffffff"),
        NAMED("named", "white"),
        RGB("rgb", "rgb(255, 255, 255)"),
        STYLESHEET("stylesheet", "#ffffff", "<style>.unrelated { margin: 0 }</style>"),
        AUTHOR_SCHEME(
            "author-scheme",
            "#ffffff",
            "<meta name='color-scheme' content='light dark'><style>.unrelated { margin: 0 }</style>",
        ),
        ;

        companion object {
            fun fromArgument(value: String?): AuthoredVariant =
                entries.singleOrNull { it.argument == (value ?: HEX.argument) }
                    ?: error("Unrecognized authored variant")
        }
    }

    private fun <T : Any> await(description: String, capture: WindowCapture, body: () -> T?): T {
        val end = SystemClock.uptimeMillis() + 12_000
        while (SystemClock.uptimeMillis() < end) {
            capture.onMain(body)?.let { return it }
            SystemClock.sleep(16)
        }
        error("Timed out waiting for " + description)
    }
}
