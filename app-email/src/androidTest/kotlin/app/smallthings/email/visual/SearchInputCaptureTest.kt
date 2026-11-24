package app.smallthings.email.visual

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsActivity
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Captures the actual toolbar after a window-local tap even when automatic editor focus fails. */
@RunWith(AndroidJUnit4::class)
class SearchInputCaptureTest {
    @Test
    fun captureSearchAfterTap() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualFixtureScope") == "isolated-demo-search-input")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        val id = checkNotNull(args.getString("visualFixture"))
        check(id in setOf("home-search-input", "settings-search-input"))
        val context = instrumentation.targetContext
        VisualFixtureAdapter.assertIsolatedPackage(context)
        fun requireNoActivities() = instrumentation.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            check(Stage.values().filter { it != Stage.DESTROYED }.all { stage ->
                monitor.getActivitiesInStage(stage).none { it.packageName == context.packageName }
            })
        }
        requireNoActivities()
        val session = HomeOverviewVisualFixtures.seed(context)
        try {
            IsolatedVisualDisplay.runIfRequested {
                val capture = WindowCapture(instrumentation, ownedSyntheticAccountIds = { listOf(session.accountId.toString()) }) {
                    session.assertOwnedAccountsOnly()
                }
                val owner = IsolatedVisualDisplay.startActivity(
                    if (id == "home-search-input") session.homeIntent()
                    else GeneralSettingsActivity.getIntent(context, "display_preferences"),
                )
                val decor = owner.window.decorView as ViewGroup
                val deadline = SystemClock.uptimeMillis() + 10_000
                // Select the owned actionable Search control through the same native accessibility node
                // used to label the button. Dispatch a real local gesture to its current drawing bounds.
                var tapped = false
                while (!tapped && SystemClock.uptimeMillis() < deadline) {
                    tapped = capture.onMain {
                        val target = decor.descendants.firstOrNull { view ->
                            if (!view.isShown || !view.isAttachedToWindow || !view.isEnabled || !view.isLaidOut) return@firstOrNull false
                            val node = view.createAccessibilityNodeInfo()
                            node.isClickable && listOf(node.text, node.contentDescription).any {
                                it?.toString() == owner.getString(R.string.search_action)
                            }
                        } ?: return@onMain false
                        if (!decor.hasWindowFocus()) return@onMain false
                        tap(owner, decor, target)
                        true
                    }
                    if (!tapped) SystemClock.sleep(32)
                }
                check(tapped) { "Visible actionable native Search control missing." }
                var editor: EditText? = null
                val end = SystemClock.uptimeMillis() + 2_000
                while (editor == null && SystemClock.uptimeMillis() < end) {
                    editor = capture.onMain { decor.descendants.filterIsInstance<EditText>().singleOrNull { it.isShown && it.isLaidOut } }
                    if (editor == null) SystemClock.sleep(32)
                }
                val field = editor
                val state = capture.onMain {
                    val fragment = (owner as? GeneralSettingsActivity)?.supportFragmentManager?.findFragmentByTag("settings_search")
                    "editorPresent=${field != null} focused=${field?.hasFocus()} hintPresent=${!field?.hint.isNullOrBlank()} " +
                        "settingsResults=${fragment?.isVisible} width=${field?.width} height=${field?.height}"
                }
                instrumentation.sendStatus(0, Bundle().apply { putString("visualSearchAfterTap", state) })
                val initialCursor = capture.onMain { field?.isCursorVisible.also { field?.isCursorVisible = false } }
                try {
                    capture.captureActivity(owner, "$id-after-tap")
                    if (field != null) {
                        capture.onMain {
                            if (!field.hasFocus()) tap(owner, decor, field)
                            check(field.hasFocus()) { "Direct field tap did not establish input focus." }
                            field.setText("Localpart of email address exceeds the expected mailbox address length")
                            field.setSelection(field.length())
                        }
                        capture.captureActivity(owner, "$id-long-query")
                    }
                } finally {
                    if (field != null && initialCursor != null) capture.onMain { field.isCursorVisible = initialCursor }
                }
            }
        } finally {
            requireNoActivities()
            session.close()
        }
    }

    private fun tap(owner: Activity, decor: ViewGroup, view: View) {
        IsolatedVisualDisplay.beforeLocalInput(owner, decor)
        check(view.rootView === decor && view.isShown && view.width > 0 && view.height > 0)
        val root = IntArray(2).also(decor::getLocationInWindow)
        val point = IntArray(2).also(view::getLocationInWindow)
        val x = point[0] - root[0] + view.width / 2f
        val y = point[1] - root[1] + view.height / 2f
        check(x >= 0 && x < decor.width && y >= 0 && y < decor.height)
        val start = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, y, 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                check(decor.dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
    }
}
