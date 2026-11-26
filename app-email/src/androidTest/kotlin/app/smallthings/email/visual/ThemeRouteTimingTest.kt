package app.smallthings.email.visual

import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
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
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.ui.theme.api.nativePalette
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.settings.SettingsActivity
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsActivity
import app.smallthings.email.legacy.view.MessageWebView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import smallthingz.ui.components.NativeSegmentedChoice
import smallthingz.ui.text.view.ParagraphView
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ThemeRouteTimingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun switchActualThemeAndReadStoredMail() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-theme-performance")
        check(args.getString("visualFixture") == "theme-switch-reader")
        check(args.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
        val context = instrumentation.targetContext
        VisualFixtureAdapter.assertIsolatedPackage(context)
        val session = HomeOverviewVisualFixtures.seed(context)
        val settings = GlobalContext.get().get<DisplayCoreSettingsPreferenceManager>()
        fun current() = settings.getConfig().appTheme
        val original = current()
        try {
            IsolatedVisualDisplay.runIfRequested {
                val capture = WindowCapture(instrumentation, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                PerfWindowFrames(capture).use { frames ->
                    val initial = IsolatedVisualDisplay.startActivity(GeneralSettingsActivity.getIntent(context, "display_preferences")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as GeneralSettingsActivity
                    val task = initial.taskId
                    val initialNight = initial.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                    fun active(): GeneralSettingsActivity? =
                        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                            .filterIsInstance<GeneralSettingsActivity>().singleOrNull { a -> a.taskId == task &&
                                a.window.decorView.hasWindowFocus() && !a.isFinishing && !a.isDestroyed }
                    fun control(host: GeneralSettingsActivity): NativeSegmentedChoice? =
                        host.findViewById<ViewGroup>(R.id.application_theme_selector)?.descendants?.filterIsInstance<NativeSegmentedChoice>()
                            ?.singleOrNull { it.isShown && it.isLaidOut && it.getGlobalVisibleRect(Rect()) }
                    fun choice(theme: AppTheme) = when (theme) {
                        AppTheme.FOLLOW_SYSTEM -> "SYSTEM"
                        AppTheme.LIGHT -> "LIGHT"
                        AppTheme.DARK -> "DARK"
                    }
                    val modes = if (original == AppTheme.LIGHT) listOf(AppTheme.DARK, AppTheme.LIGHT) else listOf(AppTheme.LIGHT, AppTheme.DARK)
                    val sequence = if (modes.last() == original) modes else modes + original
                    sequence.forEachIndexed { index, mode ->
                        val source = await("current theme selector", capture) { active()?.takeIf { control(it) != null } }
                        val started = capture.onMain {
                            val choices = checkNotNull(control(source))
                            val id = choice(mode)
                            val slot = listOf("SYSTEM", "LIGHT", "DARK").indexOf(id)
                            val chip = checkNotNull(choices.getChildAt(slot))
                            check(choices.selectedId == choice(current()) && current() != mode && chip.isEnabled && chip.isShown)
                            IsolatedVisualDisplay.beforeLocalInput(source, source.window.decorView)
                            System.nanoTime().also { check(chip.performClick()) }
                        }
                        await("stored mode", capture) { true.takeIf { current() == mode } }
                        val stored = System.nanoTime()
                        val expectedNight = when (mode) {
                            AppTheme.LIGHT -> Configuration.UI_MODE_NIGHT_NO
                            AppTheme.DARK -> Configuration.UI_MODE_NIGHT_YES
                            AppTheme.FOLLOW_SYSTEM -> initialNight
                        }
                        val restored = await("resolved active theme and usable selected segment", capture) {
                            active()?.takeIf { a -> (a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == expectedNight &&
                                control(a)?.selectedId == choice(mode) }
                        }
                        val ready = System.nanoTime()
                        capture.onMain { IsolatedVisualDisplay.checkActivity(restored) }
                        SystemClock.sleep(180)
                        frames.report("theme-" + choice(mode).lowercase(), index + 1, started, ready, System.nanoTime(),
                            mapOf("storedModeMs" to stored, "resolvedFocusedSelectorMs" to ready))
                        if (mode != AppTheme.FOLLOW_SYSTEM && index < 2) {
                            capture.captureActivity(restored, "settings-theme-" + choice(mode).lowercase())
                            captureReader(session, capture, mode)
                            if (ThemeMailSurfaces.requested) ThemeMailSurfaces.accountSheet(session, capture, mode)
                            if (args.getString("visualThemeSettingsHome") == "true") captureSettingsHome(capture, mode)
                            await<GeneralSettingsActivity>("returned to theme controls", capture) { active()?.takeIf { control(it)?.selectedId == choice(mode) } }
                        }
                    }
                }
            }
        } finally {
            if (current() != original) {
                val live = settings.getConfig()
                settings.save(live.copy(appTheme = original))
            }
            check(current() == original)
            session.close()
        }
    }

    private fun captureSettingsHome(capture: WindowCapture, mode: AppTheme) {
        val context = instrumentation.targetContext
        val home = IsolatedVisualDisplay.startActivity(
            Intent(context, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as SettingsActivity
        try {
            val expectedNight = if (mode == AppTheme.DARK) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            await("focused settings home with theme and search", capture) {
                IsolatedVisualDisplay.checkActivity(home)
                val decor = home.window.decorView as ViewGroup
                val actualNight = home.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                val themeLabel = home.getString(R.string.settings_theme_label)
                val searchLabel = home.getString(R.string.search_action)
                val themeShown = decor.descendants.any { view ->
                    view.isShown && (view.contentDescription?.toString() == themeLabel ||
                        view is ParagraphView && view.getText().toString() == themeLabel ||
                        view is TextView && view.text.toString() == themeLabel)
                }
                val searchShown = decor.descendants.any { view ->
                    view.isShown && view.contentDescription?.toString() == searchLabel
                }
                true.takeIf { decor.hasWindowFocus() && actualNight == expectedNight && themeShown && searchShown }
            }
            capture.captureActivity(home, "settings-home-theme-${mode.name.lowercase()}")
        } finally {
            capture.onMain { IsolatedVisualDisplay.checkActivity(home); home.finish() }
            await("settings home destruction", capture) { true.takeIf { home.isDestroyed } }
        }
    }

    private fun captureReader(session: HomeOverviewVisualFixtures.Session, capture: WindowCapture, mode: AppTheme) {
        val home = IsolatedVisualDisplay.startActivity(session.homeIntent()) as MessageHomeActivity
        if (ThemeMailSurfaces.requested) ThemeMailSurfaces.sortMenu(home, capture, mode)
        val subject = PerfMail.PLAIN.subject
        val target = await("stored plain mail", capture) {
            val list = home.findViewById<RecyclerView>(R.id.message_list) ?: return@await null
            (0 until list.childCount).map(list::getChildAt).filterIsInstance<ViewGroup>().firstOrNull { row ->
                row.descendants.filterIsInstance<TextView>().any { t -> t.text.toString().contains(subject) }
            }?.getChildAt(0)?.takeIf { it.isShown && it.isClickable && home.window.decorView.hasWindowFocus() }
        }
        capture.onMain { IsolatedVisualDisplay.beforeLocalInput(home, home.window.decorView); check(target.performClick()) }
        fun selectedBody(): MessageWebView? {
            val reader = home.findViewById<ViewGroup>(R.id.message_view_container) ?: return null
            if (!reader.isShown || !reader.hasWindowFocus() || reader.translationX != 0f || reader.alpha != 1f) return null
            return reader.descendants.filterIsInstance<ViewGroup>().firstOrNull { page ->
                page.id == R.id.message_view && page.isShown &&
                    page.findViewById<TextView>(R.id.subject)?.text?.toString() == subject
            }?.findViewById<MessageWebView>(R.id.message_content)?.takeIf {
                it.isAttachedToWindow && it.isShown && it.progress == 100 && it.contentHeight > 0 &&
                    it.getGlobalVisibleRect(Rect())
            }
        }
        val (web, document) = await("committed reader with known subject", capture) {
            selectedBody()?.let { body -> body.committedReaderDocumentUrl?.let { body to it } }
        }
        fun requireDocument() = check(selectedBody() === web && web.committedReaderDocumentUrl == document) {
            "The selected reader document changed during theme capture."
        }
        val ready = CountDownLatch(1)
        capture.onMain {
            requireDocument()
            web.postVisualStateCallback(1L, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) { web.postOnAnimation { ready.countDown() } }
            })
        }
        check(ready.await(3, TimeUnit.SECONDS))
        capture.onMain { requireDocument() }
        // findAllAsync paints the live document. Verify the same body after taking its clean image.
        val file = capture.captureActivity(home, "reader-theme-" + mode.name.lowercase())
        val data = try {
            capture.onMain { requireDocument() }
            val end = SystemClock.uptimeMillis() + 8_000
            var found = false
            while (!found && SystemClock.uptimeMillis() < end) {
                val latch = CountDownLatch(1)
                capture.onMain {
                    requireDocument()
                    web.setFindListener { _, count, done ->
                        if (done) {
                            found = count > 0
                            latch.countDown()
                        }
                    }
                    web.findAllAsync(PerfMail.PLAIN.text)
                }
                check(latch.await(3, TimeUnit.SECONDS))
            }
            check(found)
            capture.onMain {
                requireDocument()
                val xy = IntArray(2).also(web::getLocationInWindow)
                val d = home.window.decorView
                val geo = IntArray(2).also(d::getLocationInWindow)
                Triple(Rect(xy[0] - geo[0], xy[1] - geo[1], xy[0] - geo[0] + web.width, xy[1] - geo[1] + web.height),
                    home.nativePalette().surface, d.width)
            }
        } catch (failure: Throwable) {
            file.delete()
            File(file.parentFile, file.nameWithoutExtension + ".json").delete()
            throw failure
        } finally {
            capture.onMain {
                if (web.committedReaderDocumentUrl == document) {
                    web.setFindListener(null)
                    web.clearMatches()
                }
            }
        }
        val image = checkNotNull(BitmapFactory.decodeFile(file.absolutePath))
        try {
            val rect = data.first
            check(rect.intersect(0, 0, image.width, image.height) && rect.height() > 3)
            val y = rect.bottom - 3
            val samples = JSONArray()
            for (fraction in listOf(.15f, .5f, .85f)) {
                val x = rect.left + ((rect.width() - 1) * fraction).toInt()
                samples.put(image.getPixel(x, y))
            }
            instrumentation.sendStatus(0, Bundle().apply { putString("emailReaderTheme", JSONObject().put("mode", mode.name)
                .put("viewportPx", data.third).put("webBounds", rect.toShortString()).put("softwarePaletteSurface", data.second)
                .put("bottomBlankRasterArgb", samples).put("png", file.name).toString()) })
        } finally { image.recycle() }
        capture.onMain { IsolatedVisualDisplay.beforeLocalInput(home, home.window.decorView); home.finish() }
    }

    private fun <T : Any> await(description: String, capture: WindowCapture, body: () -> T?): T {
        val deadline = SystemClock.uptimeMillis() + 12_000
        while (SystemClock.uptimeMillis() < deadline) {
            capture.onMain(body)?.let { return it }
            SystemClock.sleep(8)
        }
        error("Could not observe " + description)
    }
}
