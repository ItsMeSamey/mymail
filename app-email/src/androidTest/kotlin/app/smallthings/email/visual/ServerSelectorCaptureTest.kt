package app.smallthings.email.visual

import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.autofill.AutofillManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import androidx.core.view.descendants
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.text.view.ParagraphView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.FragmentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opens only an actual production selector over immutable synthetic server state. */
@RunWith(AndroidJUnit4::class)
class ServerSelectorCaptureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun captureActualSelectorWindow(): Unit = IsolatedVisualDisplay.runIfRequested {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        assumeTrue("Exact popup Window-from-View capture requires API34.", Build.VERSION.SDK_INT >= 34)
        check(args.getString("visualFixtureScope") == "synthetic-server-selector")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        val id = checkNotNull(args.getString("visualFixture"))
        check(id in ServerSelectorVisualFixtures.ids)
        VisualFixtureAdapter.assertEmptyFixture(instrumentation.targetContext)
        var session: ServerSelectorVisualFixtures.Session? = null
        lateinit var activity: FragmentActivity
        lateinit var capture: WindowCapture
        capture = WindowCapture(instrumentation) {
            VisualFixtureAdapter.assertEmptyFixture(instrumentation.targetContext)
            session?.assertReady()
            val root = checkNotNull(if (IsolatedVisualDisplay.isActive()) {
                IsolatedVisualDisplay.ownedRoot(capture.automation, activity, session?.decor ?: activity.window.decorView)
            } else capture.automation.rootInActiveWindow)
            check(root.packageName?.toString() == VisualFixtureAdapter.expectedPackage)
            check(nodes(root).filter { it.isVisibleToUser && it.isEditable }.all {
                it.isShowingHintText || it.text.isNullOrEmpty() ||
                    it.text.toString() in ServerVisualFixtures.permittedEditableValues
            }) { "Unexpected editable content; capture aborted." }
        }
        activity = IsolatedVisualDisplay.startActivity(Intent().apply {
            component = ComponentName(VisualFixtureAdapter.expectedPackage, "app.smallthings.email.visual.VisualFixtureActivity")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }) as FragmentActivity
        var renderer: View? = null
        try {
            val root = capture.onMain {
                activity.window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                activity.getSystemService(AutofillManager::class.java)?.cancel()
                FrameLayout(activity).apply {
                    isFocusableInTouchMode = true
                    renderer = ServerVisualFixtures.create(activity, ServerSelectorVisualFixtures.baseFixtureId(id))
                    addView(checkNotNull(renderer), FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                    ))
                    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                        view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                        WindowInsetsCompat.CONSUMED
                    }
                    activity.setContentView(this)
                    ViewCompat.requestApplyInsets(this)
                    requestFocus()
                }
            }
            val deadline = SystemClock.uptimeMillis() + 10_000
            while (!capture.onMain { root.isAttachedToWindow && root.isLaidOut && root.width > 0 && root.height > 0 }) {
                check(SystemClock.uptimeMillis() < deadline) { "Server renderer did not layout." }
                SystemClock.sleep(100)
            }
            capture.onMain {
                activity.currentFocus?.clearFocus()
                root.requestFocus()
                activity.getSystemService(InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
            }
            instrumentation.waitForIdleSync()
            val key = when {
                "-protocol-" in id -> "account_server_settings_protocol_type_label"
                "-security-" in id -> "account_server_settings_security_label"
                else -> "account_server_settings_authentication_label"
            }
            val title = activity.getString(activity.resources.getIdentifier(key, "string", activity.packageName))
            val forkDropdown = VisualFixtureAdapter.sourceKind == "fork" && ("-protocol-" !in id || capture.onMain {
                root.getDropdownByTitle(title) != null
            })
            if (forkDropdown) {
                // The immutable server renderer records presentation and cancellation only.
                AnchoredChoiceFixture(activity, capture).exercise(title, id, commit = false)
            } else {
                val opened = ServerSelectorVisualFixtures.open(activity, id, capture)
                session = opened
                opened.assertReady()
                when (opened.captureKind) {
                    ServerSelectorVisualFixtures.CaptureKind.ACTIVITY -> capture.captureActivity(activity, id)
                    ServerSelectorVisualFixtures.CaptureKind.OWNED_WINDOW -> capture.captureViewWindow(activity, opened.decor, id)
                }
            }
        } finally {
            try {
                session?.close()
            } finally {
                capture.onMain {
                    try {
                        // Reference adapter is a ComposeView; keep the shared runner Compose-free.
                        renderer?.javaClass?.methods?.singleOrNull {
                            it.name == "disposeComposition" && it.parameterCount == 0
                        }?.invoke(renderer)
                        (renderer as? AutoCloseable)?.close()
                    } finally {
                        if (!activity.isDestroyed) activity.setContentView(FrameLayout(activity))
                        activity.viewModelStore.clear()
                        activity.finish()
                    }
                }
                instrumentation.waitForIdleSync()
            }
        }
    }

    private fun ViewGroup.getDropdownByTitle(title: String) = descendants.filterIsInstance<NativeDropdown<*>>().firstOrNull { field ->
        field.isShown && field.descendants.any { it.contentDescription?.toString() == title || it is ParagraphView && it.getText().toString() == title }
    }

    private fun nodes(root: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(root)
        for (index in 0 until root.childCount) root.getChild(index)?.let { yieldAll(nodes(it)) }
    }
}
