package app.smallthings.email.visual

import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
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
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.legacy.ui.messageview.MessageViewContainerFragment
import app.smallthings.email.legacy.ui.messageview.MessageViewFragment
import app.smallthings.email.legacy.view.MessageWebView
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

    @Test fun warmedReaderFollowsAppThemeRecreation() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualFixture") == "reader-media-theme-recreation")
        check(args.getString("visualFixtureScope") == "isolated-demo-reader-contrast")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
        val context = ins.targetContext
        VisualFixtureAdapter.assertEmptyFixture(context)
        check(context.checkSelfPermission(android.Manifest.permission.INTERNET) ==
            android.content.pm.PackageManager.PERMISSION_DENIED)
        ins.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            check(Stage.values().filter { it != Stage.DESTROYED }.none { stage ->
                monitor.getActivitiesInStage(stage).any { it.packageName == context.packageName }
            })
        }
        val koin = GlobalContext.get()
        val settings = koin.get<DisplayCoreSettingsPreferenceManager>()
        val original = settings.getConfig().appTheme
        val session = HomeOverviewVisualFixtures.seed(context)
        val subject = "Owned media theme recreation"
        val uid = "qa-reader-media-theme-recreation"
        try {
            settings.save(settings.getConfig().copy(appTheme = AppTheme.LIGHT))
            session.assertOwnedAccountsOnly()
            val folder = koin.get<BackendStorageFactory>().createBackendStorage(session.accountId).getFolder("inbox")
            check(uid !in folder.getMessageServerIds())
            val html = "<html><head><meta name='color-scheme' content='light dark'><style>" +
                ".paper{background:#fff;color:#000;padding:16px}.paper span{color:#0000ff}" +
                "@media(prefers-color-scheme:dark){.paper{background:#22354a;color:#ffe9bb}.paper span{color:#ffa24d}}" +
                "</style></head><body><div class='paper'>Media paper MMMM<br><span>MMMM MEDIA MMMM</span></div></body></html>"
            val raw = listOf("From: author@example.invalid", "To: reader@example.invalid", "Subject: $subject",
                "Date: Tue, 1 Jan 2030 12:03:00 +0000", "Message-ID: <$uid@example.invalid>",
                "MIME-Version: 1.0", "Content-Type: text/html; charset=utf-8", "", html).joinToString("\r\n")
            val message = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }.apply { this.uid = uid }
            runBlocking { folder.saveMessage(message, MessageDownloadState.FULL) }
            check(uid in folder.getMessageServerIds())
            IsolatedVisualDisplay.runIfRequested {
                val capture = WindowCapture(ins, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                val phases = mutableListOf<String>()
                capture.onMain { ReaderOpenQaTrace.observeForQa { _, phase, _, _, _ -> phases.add(phase); Unit } }
                try {
                    val launched = IsolatedVisualDisplay.startActivity(session.homeIntent())
                    val taskId = capture.onMain { launched.taskId }
                    fun owner(dark: Boolean, retired: MessageHomeActivity? = null) = await("focused themed owner", capture) {
                        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                            .filterIsInstance<MessageHomeActivity>().singleOrNull {
                                it !== retired && (retired == null || retired.isDestroyed) && it.taskId == taskId &&
                                    it.window.decorView.hasWindowFocus() && it.nativeThemeIsDark() == dark
                            }?.also(IsolatedVisualDisplay::checkActivity)
                    }
                    fun renderer(home: MessageHomeActivity, dark: Boolean) = await("same indexed reader document", capture) {
                        val container = home.supportFragmentManager.fragments.filterIsInstance<MessageViewContainerFragment>()
                            .singleOrNull { it.isAdded } ?: return@await null
                        val ref = container.messageReference
                        if (ref.accountId != session.accountId || ref.folderId != session.inboxFolderId || ref.uid != uid) return@await null
                        val page = container.childFragmentManager.fragments.filterIsInstance<MessageViewFragment>()
                            .singleOrNull { it.isResumed && it.messageReference == ref }?.view ?: return@await null
                        if (page.findViewById<TextView>(R.id.subject)?.text?.toString() != subject) return@await null
                        page.findViewById<MessageWebView>(R.id.message_content)?.takeIf {
                            it.isShown && it.context.nativeThemeIsDark() == dark && it.committedReaderDocumentUrl != null &&
                                it.contentHeight > 0 && it.settings.blockNetworkLoads && !it.settings.javaScriptEnabled
                        }
                    }
                    val light = owner(false)
                    val oldPool = capture.onMain { light.readerWebViewPool.also { it.warm() } }
                    val row = await("indexed inbox row", capture) {
                        val list = light.findViewById<RecyclerView>(R.id.message_list) ?: return@await null
                        (0 until list.childCount).map(list::getChildAt).filterIsInstance<ViewGroup>().firstOrNull { item ->
                            item.descendants.filterIsInstance<TextView>().any { it.text.toString().contains(subject) }
                        }?.getChildAt(0)?.takeIf { it.isShown && it.isClickable }
                    }
                    capture.onMain {
                        IsolatedVisualDisplay.beforeLocalInput(light, light.window.decorView)
                        check("spare-warm-dispatched" in phases)
                        phases.clear()
                        check(row.performClick())
                    }
                    val oldWeb = renderer(light, false)
                    check(capture.onMain { "renderer-acquired-spare" in phases })
                    val lightBounds = captureMediaPaper(capture, light, oldWeb, false)
                    session.assertOwnedAccountsOnly()
                    settings.save(settings.getConfig().copy(appTheme = AppTheme.DARK))
                    val dark = owner(true, retired = light)
                    val newWeb = renderer(dark, true)
                    await("replacement pool and retired light reader", capture) {
                        Unit.takeIf {
                            dark.readerWebViewPool !== oldPool && newWeb !== oldWeb &&
                                !oldWeb.isAttachedToWindow && oldWeb.committedReaderDocumentUrl == null
                        }
                    }
                    check(captureMediaPaper(capture, dark, newWeb, true) == lightBounds)
                    ins.sendStatus(0, Bundle().apply { putString("readerMediaThemeRecreation", "verified") })
                } finally {
                    capture.onMain { ReaderOpenQaTrace.observeForQa(null) }
                }
            }
        } finally {
            try {
                settings.save(settings.getConfig().copy(appTheme = original))
                check(settings.getConfig().appTheme == original)
            } finally {
                session.close()
            }
        }
    }

    private fun captureMediaPaper(capture: WindowCapture, home: MessageHomeActivity, web: MessageWebView, dark: Boolean): Rect {
        val fence = CountDownLatch(1)
        capture.onMain {
            val light = android.util.TypedValue()
            check(web.context.theme.resolveAttribute(android.R.attr.isLightTheme, light, true) &&
                light.type == android.util.TypedValue.TYPE_INT_BOOLEAN && (light.data == 0) == dark)
            web.postVisualStateCallback(1, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) { web.postOnAnimation { fence.countDown() } }
            })
        }
        check(fence.await(5, TimeUnit.SECONDS))
        fun bounds() = capture.onMain {
            Rect().also {
                check(web.getLocalVisibleRect(it) && it.top == 0 && it.width() == web.width)
                val xy = IntArray(2).also(web::getLocationInWindow)
                val base = IntArray(2).also(home.window.decorView::getLocationInWindow)
                it.offset(xy[0] - base[0], xy[1] - base[1])
            }
        }
        val area = bounds()
        val mode = if (dark) "dark" else "light"
        val file = capture.captureActivity(home, "reader-media-theme-recreation-$mode")
        check(area == bounds())
        val image = checkNotNull(BitmapFactory.decodeFile(file.absolutePath))
        try {
            val fill = if (dark) Color.rgb(34, 53, 74) else Color.WHITE
            val ink = if (dark) Color.rgb(255, 233, 187) else Color.BLACK
            val accent = if (dark) Color.rgb(255, 162, 77) else Color.BLUE
            check(area.width() >= 16 && area.height() > 8)
            for (y in area.top + 2 until area.top + 6) for (x in area.left + area.width() / 4 until area.left + area.width() * 3 / 4) {
                check(image.getPixel(x, y) == fill) { "Missing $mode media-query paper at ($x,$y)" }
            }
            val pixels = IntArray(area.width() * area.height())
            image.getPixels(pixels, 0, area.width(), area.left, area.top, area.width(), area.height())
            check(pixels.count { it == ink } >= 8 && pixels.count { it == accent } >= 8)
        } finally {
            image.recycle()
        }
        return area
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
