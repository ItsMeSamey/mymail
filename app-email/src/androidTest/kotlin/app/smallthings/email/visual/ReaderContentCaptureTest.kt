package app.smallthings.email.visual

import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.ViewGroup
import android.view.autofill.AutofillManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.FragmentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Actual reader content renderer: header/body only, excluding outer navigation chrome. */
@RunWith(AndroidJUnit4::class)
class ReaderContentCaptureTest {
    @Test
    fun captureActualReaderContent(): Unit = IsolatedVisualDisplay.runIfRequested {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualFixtureScope") == "synthetic-reader-content")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        val id = checkNotNull(args.getString("visualFixture"))
        check(id in ReaderContentVisualFixtures.ids)
        VisualFixtureAdapter.assertEmptyFixture(instrumentation.targetContext)
        var fixture: ReaderContentVisualFixtures.Session? = null
        lateinit var capture: WindowCapture
        capture = WindowCapture(instrumentation) {
            VisualFixtureAdapter.assertEmptyFixture(instrumentation.targetContext)
            capture.onMain {
                val ready = checkNotNull(fixture)
                ready.assertSafe()
                check(ready.isReady())
                check(views(ready.view).filterIsInstance<EditText>().all { it.text.isNullOrEmpty() })
            }
        }
        val activity = IsolatedVisualDisplay.startActivity(Intent().apply {
            component = ComponentName(VisualFixtureAdapter.expectedPackage, "app.smallthings.email.visual.VisualFixtureActivity")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }) as FragmentActivity
        var originalCallback: Window.Callback? = null
        try {
            capture.onMain {
                originalCallback = activity.window.callback
                val callback = checkNotNull(originalCallback)
                activity.window.callback = object : Window.Callback by callback {
                    override fun dispatchTouchEvent(event: MotionEvent) = true
                    override fun dispatchKeyEvent(event: KeyEvent) = true
                    override fun dispatchGenericMotionEvent(event: MotionEvent) = true
                }
                activity.window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                activity.getSystemService(AutofillManager::class.java)?.cancel()
                val created = ReaderContentVisualFixtures.create(activity, id)
                fixture = created
                val frame = FrameLayout(activity).apply {
                    isFocusableInTouchMode = true
                    addView(created.view, FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                    ))
                    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                        view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                        WindowInsetsCompat.CONSUMED
                    }
                }
                activity.setContentView(frame)
                ViewCompat.requestApplyInsets(frame)
                frame.requestFocus()
            }
            val deadline = SystemClock.uptimeMillis() + 15_000
            while (!capture.onMain { checkNotNull(fixture).isReady() }) {
                check(SystemClock.uptimeMillis() < deadline) { "Synthetic reader content did not become visually ready." }
                SystemClock.sleep(100)
            }
            instrumentation.waitForIdleSync()
            capture.captureActivity(activity, id)
        } finally {
            capture.onMain {
                try {
                    originalCallback?.let { activity.window.callback = it }
                    if (!activity.isDestroyed) activity.setContentView(FrameLayout(activity))
                } finally {
                    try {
                        fixture?.close()
                    } finally {
                        activity.viewModelStore.clear()
                        activity.finish()
                    }
                }
            }
            instrumentation.waitForIdleSync()
        }
    }

    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) yieldAll(views(root.getChildAt(index)))
    }
}
