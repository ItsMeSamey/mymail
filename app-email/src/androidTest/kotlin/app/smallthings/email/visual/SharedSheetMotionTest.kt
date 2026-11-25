package app.smallthings.email.visual

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.ViewTreeObserver
import androidx.core.view.descendants
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogFragmentFactory
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeStandardIconButtonView

/** Measure a fixed point on the real archive prompt in its own window on the physical device. */
@RunWith(AndroidJUnit4::class)
class SharedSheetMotionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun captureArchiveSheetMotion() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-sheet-motion")
        check(args.getString("visualFixture") == "motion-archive-sheet")
        check(args.getString("visualSourceRevision")?.matches(Regex("[0-9a-f]{40}")) == true)
        check(args.getString("visualMotionSystemScales") == "1/1/1")
        val scales = readMotionScales(context)
        check(scales == listOf(1f, 1f, 1f))
        VisualFixtureAdapter.assertIsolatedPackage(context)
        instrumentation.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            check(Stage.values().filter { it != Stage.DESTROYED }.all { stage ->
                monitor.getActivitiesInStage(stage).none { it.packageName == context.packageName }
            })
        }
        val session = HomeOverviewVisualFixtures.seed(context)
        val report = try {
            IsolatedVisualDisplay.runIfRequested {
                val capture = WindowCapture(instrumentation, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                val owner = IsolatedVisualDisplay.startActivity(Intent().apply {
                    component = ComponentName(context, "app.smallthings.email.visual.VisualFixtureActivity")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }) as FragmentActivity
                measure(owner, session, capture)
            }
        } finally {
            session.close()
        }
        check(scales == readMotionScales(context))
        report.put("animationScalesBefore", JSONArray(scales)).put("animationScalesAfter", JSONArray(readMotionScales(context)))
        instrumentation.sendStatus(0, Bundle().apply { putString("visualSheetMotion", report.toString()) })
    }

    private fun measure(owner: FragmentActivity, session: HomeOverviewVisualFixtures.Session, capture: WindowCapture): JSONObject {
        val fm = owner.supportFragmentManager
        val key = SetupArchiveFolderDialogFragmentFactory.RESULT_CODE_DISMISS_REQUEST_KEY
        var dismissals = 0
        val commits = mutableListOf<Frame>()
        var closing = false
        lateinit var sheet: NativeActionSheet
        lateinit var decor: ViewGroup
        lateinit var header: NativeStandardIconButtonView
        lateinit var sheetRoot: ViewGroup
        lateinit var panel: View
        fun expandedTop(): Int {
            val ime = checkNotNull(sheetRoot.rootWindowInsets).getInsets(WindowInsets.Type.ime()).bottom
            return (sheetRoot.height - ime - panel.height).coerceAtLeast(0)
        }
        var stopObserving: (() -> Unit)? = null
        await("archive host focus") { capture.onMain { owner.window.decorView.hasWindowFocus() } }
        try {
            capture.onMain {
                IsolatedVisualDisplay.beforeLocalInput(owner, owner.window.decorView)
                fm.setFragmentResultListener(key, owner) { _, _ -> dismissals++ }
                GlobalContext.get().get<SetupArchiveFolderDialogFragmentFactory>().show(session.accountId.toString(), fm)
                // Bind before the dialog's first traversal. No elapsed opening time is inferred from this call.
                fm.executePendingTransactions()
                sheet = fm.fragments.filterIsInstance<DialogFragment>().single().dialog as NativeActionSheet
                decor = checkNotNull(sheet.window).decorView as ViewGroup
                header = decor.descendants.filterIsInstance<NativeStandardIconButtonView>().single()
                // The bottom sheet installs its own root as the dialog content. The direct
                // child containing the close control is its moving panel.
                val content = decor.findViewById<ViewGroup>(android.R.id.content)
                check(content.childCount == 1)
                sheetRoot = content.getChildAt(0) as ViewGroup
                panel = generateSequence<View>(header) { it.parent as? View }.single { it.parent === sheetRoot }
                val xy = IntArray(2)
                val observer = ViewTreeObserver.OnPreDrawListener {
                    if (decor.isAttachedToWindow && decor.hasWindowFocus() && header.isLaidOut && header.isShown) {
                        header.getLocationInWindow(xy)
                        val phase = closing
                        val y = xy[1]
                        val height = decor.height
                        val top = panel.top
                        val anchor = expandedTop()
                        val drawn = System.nanoTime()
                        decor.viewTreeObserver.registerFrameCommitCallback {
                            synchronized(commits) { commits += Frame(phase, y, height, top, anchor, drawn, System.nanoTime()) }
                        }
                    }
                    true
                }
                decor.viewTreeObserver.addOnPreDrawListener(observer)
                stopObserving = { if (decor.viewTreeObserver.isAlive) decor.viewTreeObserver.removeOnPreDrawListener(observer) }
            }
            // Wait for the opening movement, then for the same committed position to remain at rest.
            var lastY: Int? = null
            var stationarySince = 0L
            await("committed and stationary open archive header") {
                val y = capture.onMain {
                    if (!sheet.hasCurrentWindowFocus || !sheet.acceptsContentActions || !header.isLaidOut ||
                        panel.height <= 0 || panel.top != expandedTop()) null
                    else IntArray(2).also(header::getLocationInWindow)[1]
                }
                val now = SystemClock.uptimeMillis()
                if (y != lastY) { lastY = y; stationarySince = now }
                y != null && now - stationarySince >= 150 &&
                    synchronized(commits) { commits.any { !it.closing && it.y == y && it.top == it.anchor } &&
                        visibleTravel(commits, closing = false, openY = y) }
            }
            val openY = checkNotNull(lastY)
            capture.onMain {
                IsolatedVisualDisplay.beforeLocalInput(owner, decor)
                check(!owner.window.decorView.hasWindowFocus() && dismissals == 0 && panel.top == expandedTop())
                closing = true
                val close = header.descendants.single { it.hasOnClickListeners() && it.isShown }
                check(close.performClick() && sheet.isShowing && !sheet.acceptsContentActions)
            }
            await("dismissal of the archive prompt and restored host focus") {
                capture.onMain {
                    !sheet.isShowing && !header.isAttachedToWindow && dismissals == 1 &&
                        fm.fragments.none { it is DialogFragment } && owner.window.decorView.hasWindowFocus()
                }
            }
            await("committed intermediate closing positions") {
                synchronized(commits) { visibleTravel(commits, closing = true, openY = openY) }
            }
            session.assertOwnedAccountsOnly()
            val frames = synchronized(commits) { commits.sortedBy { it.drawNanos } }
            val settled = frames.last { !it.closing && it.y == openY && it.top == it.anchor }
            return JSONObject().put("settledPanelTopPx", settled.top).put("expandedAnchorPx", settled.anchor)
                .put("fixture", "motion-archive-sheet").put("windowPoint", "header-close-control-top")
                .put("settledOpenYPx", openY).put("dismissalResults", dismissals).put("restoredOwnerFocus", true)
                .put("frames", JSONArray(frames.map { frame ->
                    JSONObject().put("phase", if (frame.closing) "close" else "open")
                        .put("yPx", frame.y).put("windowHeightPx", frame.height)
                        .put("panelTopPx", frame.top).put("expandedAnchorPx", frame.anchor)
                        .put("preDrawNanos", frame.drawNanos).put("committedNanos", frame.commitNanos)
                }))
        } finally {
            capture.onMain {
                fm.clearFragmentResultListener(key)
                stopObserving?.invoke()
            }
        }
    }

    private data class Frame(
        val closing: Boolean, val y: Int, val height: Int, val top: Int, val anchor: Int,
        val drawNanos: Long, val commitNanos: Long,
    )

    private fun visibleTravel(frames: List<Frame>, closing: Boolean, openY: Int): Boolean {
        val positions = frames.filter { it.closing == closing && it.y > openY + 1 && it.y < it.height }
            .sortedBy { it.drawNanos }
        return positions.zipWithNext().any { (a, b) -> if (closing) b.y > a.y else b.y < a.y }
    }

    private fun await(description: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 10_000
        while (!condition()) {
            check(SystemClock.uptimeMillis() < end) { "Timed out waiting for " + description }
            SystemClock.sleep(16)
        }
    }
}
