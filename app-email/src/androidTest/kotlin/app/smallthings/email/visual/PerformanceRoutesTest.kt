package app.smallthings.email.visual

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.GravityCompat
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.DialogFragment
import androidx.preference.Preference
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.settings.SettingsActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsFragment
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import smallthingz.ui.text.view.ParagraphView

@RunWith(AndroidJUnit4::class)
class PerformanceRoutesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun measureRealRoutes() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-performance")
        check(args.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
        val id = checkNotNull(args.getString("visualFixture"))
        val backDifferent = id == "perf-reader-back-different"
        val mail = if (backDifferent) PerfMail.BACK_A else PerfMail.values().singleOrNull {
            it !in PerfMail.backRows && "perf-reader-" + it.name.lowercase() == id
        }
        val settingsFromInbox = id == "perf-settings-from-inbox"
        check(mail != null || id == "perf-settings" || settingsFromInbox)
        val settingsSampling = args.getString("visualSettingsSampling")
        check(settingsSampling == null || (id == "perf-settings" && settingsSampling in setOf("main-stack", "art-method", "account-layout-calls")))
        val readerTiming = args.getString("visualReaderTiming")
        check(readerTiming == null || (mail != null && readerTiming in setOf("fast-open", "ready-idle", "touch-down-open")))
        if (backDifferent) check(readerTiming == "touch-down-open" && args.getString("visualReaderSampling") == null)
        if (readerTiming == "touch-down-open") {
            check(mail == PerfMail.PLAIN || mail == PerfMail.HTML || backDifferent)
            check(context.checkSelfPermission(android.Manifest.permission.INTERNET) ==
                android.content.pm.PackageManager.PERMISSION_DENIED)
        }
        val readerSampling = args.getString("visualReaderSampling")
        val preHome = readerSampling == "art-method-pre-home"
        check(readerSampling == null || mail == PerfMail.PLAIN &&
            ((readerSampling == "art-method" && readerTiming == "fast-open") || (preHome && readerTiming == "touch-down-open")))
        if (mail?.measuresAction == true) {
            check(readerTiming == "fast-open" && readerSampling == null)
            check(context.checkSelfPermission(android.Manifest.permission.INTERNET) ==
                android.content.pm.PackageManager.PERMISSION_DENIED)
        }
        VisualFixtureAdapter.assertIsolatedPackage(context)
        instrumentation.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            check(Stage.values().filter { it != Stage.DESTROYED }.all { stage ->
                monitor.getActivitiesInStage(stage).none { it.packageName == context.packageName }
            })
        }
        val artSamples = if (settingsSampling == "art-method" || readerSampling != null) SettingsArtMethodSamples(instrumentation, args) else null
        val layoutCalls = if (settingsSampling == "account-layout-calls") AccountLayoutCallTrace(instrumentation, args) else null
        val trace: AutoCloseable? = artSamples ?: layoutCalls
        trace.use {
            val session = HomeOverviewVisualFixtures.seed(context, populateInbox = !backDifferent)
            try {
                if (app.smallthings.email.android.BuildConfig.BUILD_TYPE == "benchmarkDelivery") {
                    DeliveryReaderFlags.verify(instrumentation)
                }
                if (backDifferent) BackDifferentTiming.seed(session) else mail?.seed(session)
                IsolatedVisualDisplay.runIfRequested {
                    val capture = WindowCapture(instrumentation, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                    PerfWindowFrames(capture, settingsTimingCohort = (readerSampling ?: settingsSampling)?.let { "$it-diagnostic" }, accountLayoutCalls = layoutCalls).use { frames ->
                        if (mail != null) {
                            val cohort = when {
                                backDifferent -> BackDifferentTiming.COHORT
                                preHome -> ReaderOpenTiming.PRE_HOME_COHORT
                                readerSampling != null -> "fast-open-art-method-diagnostic"
                                else -> readerTiming
                            }
                            cohort?.let { ReaderOpenTiming(it, capture) }.use { timing ->
                                fun runReader() {
                                    val intent = session.homeIntent()
                                    if (preHome) {
                                        checkNotNull(artSamples).begin(SettingsArtMethodSamples.Opening.PRE_HOME_READER)
                                        checkNotNull(timing).markPreHomeLaunch()
                                    }
                                    val home = IsolatedVisualDisplay.startActivity(intent) as MessageHomeActivity
                                    PerformanceReaderFixture.measure(home, session, mail, capture, frames, timing, artSamples)
                                }
                                if (artSamples == null) runReader() else artSamples.measure { runReader() }
                            }
                        } else if (settingsFromInbox) {
                            measureSettingsFromInbox(capture, frames, session)
                        } else {
                            val samples = if (settingsSampling == "main-stack") SettingsMainThreadSamples(instrumentation) else null
                            samples.use {
                                if (artSamples != null) artSamples.measure { measureSettings(capture, frames, session, null, artSamples) }
                                else try {
                                    measureSettings(capture, frames, session, samples, null, layoutCalls)
                                } finally {
                                    layoutCalls?.endObservation()
                                }
                            }
                        }
                    }
                }
            } finally {
                session.close()
            }
            artSamples?.handToCollector()
            layoutCalls?.publish()
        }
    }

    private fun <T : Any> await(description: String, capture: WindowCapture, checkState: () -> T?): T {
        val deadline = SystemClock.uptimeMillis() + 12_000
        while (SystemClock.uptimeMillis() < deadline) {
            capture.onMain(checkState)?.let { return it }
            SystemClock.sleep(8)
        }
        error("Timed out observing " + description)
    }

    private fun visible(view: View) = view.isShown && view.isAttachedToWindow && view.isLaidOut && view.getGlobalVisibleRect(Rect())

    private fun label(root: View, text: String): View? {
        if (root !is ViewGroup) return null
        return root.descendants.firstOrNull { v ->
            val value = when (v) {
                is TextView -> v.text
                is ParagraphView -> v.getText()
                else -> null
            }
            (value?.toString() == text || v.contentDescription?.toString() == text) && visible(v)
        }
    }

    private fun tap(host: Activity, window: View, view: View): Long {
        IsolatedVisualDisplay.beforeLocalInput(host, window)
        check(view.rootView === window && visible(view))
        val position = IntArray(2).also(view::getLocationInWindow)
        val origin = IntArray(2).also(window::getLocationInWindow)
        val rect = Rect().also { check(view.getLocalVisibleRect(it)) }
        val x = position[0] - origin[0] + rect.exactCenterX()
        val y = position[1] - origin[1] + rect.exactCenterY()
        check(x >= 0 && x < window.width && y >= 0 && y < window.height)
        val down = SystemClock.uptimeMillis()
        val start = System.nanoTime()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            e.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            try { check(window.dispatchTouchEvent(e)) } finally { e.recycle() }
        }
        return start
    }

    private fun section(activity: AccountSettingsActivity, key: String): AccountSettingsFragment? =
        activity.supportFragmentManager.fragments.filterIsInstance<AccountSettingsFragment>().singleOrNull {
            it.isVisible && it.view != null && it.preferenceScreen?.key == key && it.listView.isLaidOut && it.listView.childCount > 0
        }

    private fun row(fragment: AccountSettingsFragment, key: String, capture: WindowCapture): View {
        val index = capture.onMain {
            val index = (fragment.listView.adapter as PreferencePositionCallback).getPreferenceAdapterPosition(key)
            check(index >= 0)
            (fragment.listView.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(index, 0)
            index
        }
        return await(key, capture) {
            fragment.listView.findViewHolderForAdapterPosition(index)?.itemView?.takeIf(::visible)
        }
    }

    // Tail captures the frames after actionable content appears, independently of the actionable latency.
    private fun finish(frames: PerfWindowFrames, route: String, pass: Int, start: Long, ready: Long,
        stages: Map<String, Long> = emptyMap()) {
        val remaining = 360L - (System.nanoTime() - start) / 1_000_000L
        if (remaining > 0) SystemClock.sleep(remaining)
        frames.report(route, pass, start, ready, System.nanoTime(), stages)
    }

    private fun measureSettingsFromInbox(
        capture: WindowCapture,
        frames: PerfWindowFrames,
        session: HomeOverviewVisualFixtures.Session,
    ) {
        val home = IsolatedVisualDisplay.startActivity(session.homeIntent()) as MessageHomeActivity
        val (decor, drawer, panel) = capture.onMain {
            val drawer = checkNotNull(home.findViewById<DrawerLayout>(R.id.navigation_drawer_layout))
            val panel = drawer.children.filterIsInstance<ViewGroup>().single { (it.layoutParams as DrawerLayout.LayoutParams).gravity != 0 }
            Triple(home.window.decorView, drawer, panel)
        }
        fun inboxReady(): Boolean {
            val list = home.findViewById<RecyclerView>(R.id.message_list) ?: return false
            return decor.hasWindowFocus() && !drawer.isDrawerVisible(GravityCompat.START) &&
                visible(list) && list.childCount > 0 && list.scrollState == RecyclerView.SCROLL_STATE_IDLE &&
                !list.isComputingLayout && !list.hasPendingAdapterUpdates() && !list.isAnimating &&
                HomeOverviewVisualFixtures.expectedTextFragments.all { label(list, it) != null }
        }
        await("rendered and idle fixture inbox", capture) { Unit.takeIf { inboxReady() } }
        instrumentation.waitForIdleSync()
        session.assertOwnedAccountsOnly()
        capture.onMain {
            IsolatedVisualDisplay.beforeLocalInput(home, decor)
            check(inboxReady())
            drawer.openDrawer(GravityCompat.START)
        }

        val settingsLabel = home.getString(
            context.resources.getIdentifier("navigation_drawer_dropdown_action_settings", "string", context.packageName),
        )
        fun settingsAction(): View? {
            if (!decor.hasWindowFocus() || !drawer.isDrawerOpen(GravityCompat.START)) return null
            return panel.descendants.singleOrNull { view ->
                view.contentDescription?.toString() == settingsLabel && view.isEnabled && view.isClickable &&
                    visible(view) && Rect().let { bounds ->
                        view.getLocalVisibleRect(bounds) && bounds == Rect(0, 0, view.width, view.height)
                    }
            }
        }
        await("fully visible drawer Settings action", capture, ::settingsAction)
        session.assertOwnedAccountsOnly()
        frames.beginSettingsOpening()
        val start = capture.onMain { tap(home, decor, checkNotNull(settingsAction())) }
        val (settings, focused) = await("focused Settings launched by drawer", capture) {
            val child = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<SettingsActivity>().singleOrNull { it.window.decorView.hasWindowFocus() }
                ?: return@await null
            IsolatedVisualDisplay.checkChild(home, child, SettingsActivity::class.java.name)
            child to System.nanoTime()
        }
        val ready = await("rendered Settings account row", capture) {
            settings.findViewById<RecyclerView>(R.id.settings_list)?.let { label(it, "Visual Mail") }
                ?.takeIf { settings.window.decorView.hasWindowFocus() }?.let { System.nanoTime() }
        }
        finish(frames, "settings-open-from-inbox", 1, start, ready, mapOf("focusedActivityMs" to focused))

        capture.onMain {
            IsolatedVisualDisplay.beforeLocalInput(settings, settings.window.decorView)
            settings.onBackPressedDispatcher.onBackPressed()
        }
        await("Back to the original inbox Activity", capture) {
            IsolatedVisualDisplay.checkActivity(home)
            Unit.takeIf { settings.isDestroyed && home.window.decorView === decor && decor.hasWindowFocus() }
        }
        session.assertOwnedAccountsOnly()
    }

    private fun measureSettings(
        capture: WindowCapture,
        frames: PerfWindowFrames,
        session: HomeOverviewVisualFixtures.Session,
        samples: SettingsMainThreadSamples?,
        artSamples: SettingsArtMethodSamples?,
        layoutCalls: AccountLayoutCallTrace? = null,
    ) {
        samples?.begin()
        if (artSamples != null) {
            session.assertOwnedAccountsOnly()
            artSamples.begin(SettingsArtMethodSamples.Opening.SETTINGS)
        }
        frames.beginSettingsOpening()
        val start = System.nanoTime()
        val host = IsolatedVisualDisplay.startActivity(Intent(context, SettingsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as SettingsActivity
        val launchReturned = System.nanoTime()
        fun accountRow() = host.findViewById<RecyclerView>(R.id.settings_list)?.let { list -> label(list, "Visual Mail") }
        await("settings account row", capture) { accountRow()?.takeIf { host.window.decorView.hasWindowFocus() } }
        val settingsReady = System.nanoTime()
        samples?.stop()
        artSamples?.finish(start, settingsReady, launchReturned)
        finish(frames, "settings-launch", 1, start, settingsReady, mapOf("isolatedLaunchReturnedMs" to launchReturned))
        samples?.report("settings-launch", 1, start, settingsReady)
        repeat(3) { index ->
            val pass = index + 1
            samples?.begin()
            if (pass == 1 && artSamples != null) {
                session.assertOwnedAccountsOnly()
                capture.onMain {
                    IsolatedVisualDisplay.checkActivity(host)
                    check(host.window.decorView.hasWindowFocus())
                }
                artSamples.begin(SettingsArtMethodSamples.Opening.ACCOUNT)
            }
            frames.beginSettingsOpening()
            if (layoutCalls != null) session.assertOwnedAccountsOnly()
            val entry = capture.onMain {
                layoutCalls?.arm(host)
                tap(host, host.window.decorView, checkNotNull(accountRow()))
            }
            val child = await("account overview Activity", capture) {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<AccountSettingsActivity>().singleOrNull()?.takeIf { it.window.decorView.hasWindowFocus() }
            }
            capture.onMain { IsolatedVisualDisplay.checkChild(host, child, AccountSettingsActivity::class.java.name) }
            val activityReady = System.nanoTime()
            val main = await("rendered account name row", capture) {
                section(child, "main")?.takeIf { fragment ->
                    val name = fragment.findPreference<Preference>("account_description")
                    val pos = (fragment.listView.adapter as PreferencePositionCallback).getPreferenceAdapterPosition("account_description")
                    name?.isEnabled == true && fragment.listView.findViewHolderForAdapterPosition(pos)?.itemView?.let(::visible) == true
                }
            }
            val accountReady = System.nanoTime()
            samples?.stop()
            if (pass == 1) artSamples?.finish(entry, accountReady, activityReady)
            finish(frames, "account-open", pass, entry, accountReady, mapOf("focusedActivityMs" to activityReady))
            samples?.report("account-open", pass, entry, accountReady)
            if (layoutCalls != null) {
                capture.onMain { layoutCalls.verify(child) }
                return
            }
            val notifications = row(main, "notifications", capture)
            val push = capture.onMain { tap(child, child.window.decorView, notifications) }
            await("notifications settings rendered", capture) { section(child, "notifications") }
            finish(frames, "account-section-push", pass, push, System.nanoTime())
            val pop = capture.onMain {
                IsolatedVisualDisplay.beforeLocalInput(child, child.window.decorView)
                System.nanoTime().also { child.onBackPressedDispatcher.onBackPressed() }
            }
            val restored = await("account group restored", capture) { section(child, "main") }
            finish(frames, "account-section-pop", pass, pop, System.nanoTime())

            val edit = row(restored, "account_description", capture)
            val open = capture.onMain { tap(child, child.window.decorView, edit) }
            val dialog = await("account name sheet", capture) {
                child.supportFragmentManager.fragments.filterIsInstance<DialogFragment>().mapNotNull { it.dialog }.singleOrNull { d ->
                    val w = d.window ?: return@singleOrNull false
                    frames.attach(w, "AccountNameDialog")
                    val field = w.findViewById<EditText>(android.R.id.edit)
                    w.decorView.hasWindowFocus() && field != null && field.text.toString() == "Visual Mail" && visible(field)
                }
            }
            finish(frames, "account-sheet-open", pass, open, System.nanoTime())
            val cancel = context.getString(context.resources.getIdentifier("cancel_action", "string", context.packageName))
            val dismiss = capture.onMain {
                val w = checkNotNull(dialog.window).decorView
                tap(child, w, checkNotNull(label(w, cancel)))
            }
            await("account sheet dismissed", capture) { true.takeIf { !dialog.isShowing && child.window.decorView.hasWindowFocus() } }
            finish(frames, "account-sheet-dismiss", pass, dismiss, System.nanoTime())
            val back = capture.onMain {
                IsolatedVisualDisplay.beforeLocalInput(child, child.window.decorView)
                System.nanoTime().also { child.onBackPressedDispatcher.onBackPressed() }
            }
            await("settings list restored", capture) { accountRow()?.takeIf { host.window.decorView.hasWindowFocus() } }
            finish(frames, "account-pop", pass, back, System.nanoTime())
        }
    }
}
