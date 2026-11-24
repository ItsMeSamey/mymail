package app.smallthings.email.visual

import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.descendants
import androidx.fragment.app.FragmentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.view.MessageWebView
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import smallthingz.ui.components.NativePopupMenu
import smallthingz.ui.text.view.ParagraphView

/** Exercises long-press in the actual reader WebView using a local synthetic document. */
@RunWith(AndroidJUnit4::class)
class ReaderLinkPopupCaptureTest {
    @Test
    fun captureLinkPopupAndCancel() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "synthetic-reader-content")
        check(args.getString("visualFixture") == "reader-link-popup")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        VisualFixtureAdapter.assertEmptyFixture(context)
        IsolatedVisualDisplay.runIfRequested {
            val activity = IsolatedVisualDisplay.startActivity(Intent().apply {
                component = ComponentName(context.packageName, "app.smallthings.email.visual.VisualFixtureActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }) as FragmentActivity
            var session: ReaderContentVisualFixtures.Session? = null
            lateinit var capture: WindowCapture
            capture = WindowCapture(instrumentation) {
                VisualFixtureAdapter.assertEmptyFixture(context)
                capture.onMain {
                    val content = checkNotNull(session)
                    content.assertSafe()
                    check(content.isReady())
                    val decor = activity.window.decorView as ViewGroup
                    check(decor.descendants.filterIsInstance<EditText>().none())
                }
            }
            try {
                val web = capture.onMain {
                    val content = ReaderContentVisualFixtures.create(activity, "reader-content-html")
                    session = content
                    val frame = FrameLayout(activity)
                    frame.addView(content.view)
                    ViewCompat.setOnApplyWindowInsetsListener(frame) { view, insets ->
                        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                        view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                        WindowInsetsCompat.CONSUMED
                    }
                    activity.setContentView(frame)
                    ViewCompat.requestApplyInsets(frame)
                    val reader = checkNotNull(frame.findViewById<MessageWebView>(R.id.message_content))
                    content.assertSafe()
                    reader
                }

                val ownerDecor = activity.window.decorView
                await("fresh owned reader document") {
                    capture.onMain { checkNotNull(session).isReady() && ownerDecor.hasWindowFocus() && web.isShown }
                }
                capture.onMain { checkNotNull(session).loadLocalLinkDocument(DOCUMENT) }
                await("local link document at about:blank") {
                    capture.onMain {
                        checkNotNull(session).isReady() && web.url == "about:blank" && ownerDecor.hasWindowFocus() && web.isShown
                    }
                }
                val previous = capture.onMain { WindowInspector.getGlobalWindowViews().toSet() }
                val down = SystemClock.uptimeMillis()
                val point = capture.onMain {
                    val density = web.resources.displayMetrics.density
                    (web.width * .5f) to (24f * density).coerceAtMost(web.height * .5f)
                }
                fun gesture(action: Int, decor: View) = capture.onMain {
                    IsolatedVisualDisplay.beforeLocalInput(activity, decor)
                    check(web.rootView === ownerDecor && web.isAttachedToWindow)
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point.first, point.second, 0)
                    try {
                        event.source = InputDevice.SOURCE_TOUCHSCREEN
                        val handled = web.dispatchTouchEvent(event)
                        if (action == MotionEvent.ACTION_DOWN) check(handled)
                    } finally {
                        event.recycle()
                    }
                }
                gesture(MotionEvent.ACTION_DOWN, ownerDecor)
                SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong())
                var popup: View? = null
                await("reader link popup") {
                    popup = capture.onMain {
                        WindowInspector.getGlobalWindowViews().singleOrNull { view ->
                            view !in previous && view is NativePopupMenu<*> && view.hasWindowFocus() &&
                                view.context.packageName == context.packageName &&
                                view.display?.displayId == activity.display?.displayId
                        }
                    }
                    popup != null
                }
                val decor = checkNotNull(popup)
                // Cancel the original pointer stream. An UP on the document could activate the link.
                gesture(MotionEvent.ACTION_CANCEL, decor)
                val labels = listOf(
                    LINK,
                    activity.getString(R.string.webview_contextmenu_link_view_action),
                    activity.getString(R.string.webview_contextmenu_link_share_action),
                    activity.getString(R.string.webview_contextmenu_link_copy_action),
                )
                await("reader link menu labels") {
                    capture.onMain {
                        val visibleLabels = (decor as NativePopupMenu<*>).descendants.filterIsInstance<ParagraphView>()
                            .filter { it.isShown }.map { it.getText() }.toList()
                        labels.all { it in visibleLabels }
                    }
                }
                capture.captureViewWindow(activity, decor, "reader-link-popup")
                capture.onMain {
                    IsolatedVisualDisplay.beforeLocalInput(activity, decor)
                    check(decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
                    check(decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
                }
                await("reader focus after Back") {
                    capture.onMain { !decor.isAttachedToWindow && ownerDecor.hasWindowFocus() }
                }
                capture.onMain { checkNotNull(session).assertSafe() }
            } finally {
                capture.onMain {
                    try {
                        if (!activity.isDestroyed) activity.setContentView(FrameLayout(activity))
                    } finally {
                        try {
                            session?.close()
                        } finally {
                            activity.viewModelStore.clear()
                            activity.finish()
                        }
                    }
                }
                instrumentation.waitForIdleSync()
            }
        }
    }

    private fun await(state: String, ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (ready()) return
            SystemClock.sleep(40)
        }
        error("Timed out waiting for the owned $state.")
    }

    companion object {
        private const val LINK = "https://example.invalid/reader-link"
        private const val DOCUMENT = "<!doctype html><meta name='viewport' content='width=device-width'>" +
            "<meta http-equiv='Content-Security-Policy' content=\"default-src 'none'; style-src 'unsafe-inline'\">" +
            "<body style='margin:0'><a style='display:block;min-height:64px;padding:12px' href='$LINK'>" +
            "Project reference</a></body>"
    }
}
