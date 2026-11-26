package app.smallthings.email.visual

import android.app.Activity
import android.app.Dialog
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.accessibility.AccessibilityNodeInfo
import android.view.autofill.AutofillManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Captures actual production renderers with immutable synthetic inputs.
 * The staged debug-only host supplies a blank window, theme, lifecycle and insets.
 * No accounts, messages, settings imports, external intents or notifications are persisted.
 */
@RunWith(AndroidJUnit4::class)
class SyntheticWindowCaptureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun captureSelectedRenderer(): Unit = IsolatedVisualDisplay.runIfRequested {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("visualCapture") == "true")
        check(arguments.getString("visualFixtureScope") == "synthetic-renderer")
        check(!arguments.getString("visualSourceRevision").isNullOrBlank()) { "Record the exact source tree fingerprint." }
        val id = checkNotNull(arguments.getString("visualFixture"))
        check(id in supportedIds) { "Synthetic renderer fixture is not implemented: $id" }
        VisualFixtureAdapter.assertEmptyFixture(instrumentation.targetContext)
        val dialogFixture = id == "reader-reply-actions" || id == "notification-content"
        assumeTrue(
            "Reference dialog discovery requires API 29; no display capture fallback.",
            VisualFixtureAdapter.sourceKind != "reference" || !dialogFixture || Build.VERSION.SDK_INT >= 29,
        )

        var ownerForGuard: Activity? = null
        var windowForGuard: Window? = null
        lateinit var capture: WindowCapture
        capture = WindowCapture(instrumentation) {
            VisualFixtureAdapter.assertEmptyFixture(instrumentation.targetContext)
            assertOnlySyntheticEditableText(capture, checkNotNull(ownerForGuard), checkNotNull(windowForGuard),
                if (id in ServerVisualFixtures.ids) ServerVisualFixtures.permittedEditableValues else emptySet())
        }
        val activity = IsolatedVisualDisplay.startActivity(Intent().apply {
            component = ComponentName(
                VisualFixtureAdapter.expectedPackage,
                "app.smallthings.email.visual.VisualFixtureActivity",
            )
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }) as FragmentActivity

        ownerForGuard = activity
        windowForGuard = activity.window
        var renderer: View? = null
        var dialog: Dialog? = null
        try {
            val root = capture.onMain {
                activity.window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                activity.getSystemService(AutofillManager::class.java)?.cancel()
                val frame = FrameLayout(activity).apply { isFocusableInTouchMode = true }
                renderer = when (id) {
                    in ServerVisualFixtures.ids -> ServerVisualFixtures.create(activity, id)
                    in NotificationVisualFixtures.ids -> NotificationVisualFixtures.create(activity, id)
                    in ReaderVisualFixtures.ids -> ReaderVisualFixtures.create(activity, id)
                    in ExportVisualFixtures.ids -> ExportVisualFixtures.create(activity, id)
                    in MessageRowVisualFixtures.ids -> MessageRowVisualFixtures.create(activity, id)
                    else -> error("Unknown synthetic renderer.")
                }
                frame.addView(
                    checkNotNull(renderer),
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        if (id in ReaderVisualFixtures.ids || id in MessageRowVisualFixtures.ids) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
                // Identical neutral viewport for paired renderer tests, preserving the renderer's own padding.
                ViewCompat.setOnApplyWindowInsetsListener(frame) { view, insets ->
                    val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                    view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                    WindowInsetsCompat.CONSUMED
                }
                activity.setContentView(frame)
                ViewCompat.requestApplyInsets(frame)
                frame
            }
            awaitLayout(capture, root)
            if (id in ExportVisualFixtures.ids) {
                if (VisualFixtureAdapter.sourceKind == "reference") {
                    awaitTextFragments(
                        capture, activity, activity.window,
                        setOf("Personal preview", "alex@example.invalid", "Work preview", "alex@work.example.invalid"),
                    )
                } else {
                    awaitItems(capture, checkNotNull(renderer), 3)
                }
            }
            capture.onMain {
                if (!dialogFixture) {
                    activity.currentFocus?.clearFocus()
                    root.requestFocus()
                }
                activity.getSystemService(InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
            }
            instrumentation.waitForIdleSync()
            if (dialogFixture) {
                fun resolveDialog(): Dialog? = capture.onMain {
                    if (id == "notification-content") NotificationVisualFixtures.showDialog(checkNotNull(renderer), id)
                    else ReaderVisualFixtures.showDialog(checkNotNull(renderer), id)
                }
                val deadline = SystemClock.uptimeMillis() + 10_000
                while (dialog == null && SystemClock.uptimeMillis() < deadline) {
                    dialog = resolveDialog()
                    if (dialog == null) SystemClock.sleep(100)
                }
                checkNotNull(dialog) { "The actual production Dialog did not attach; Activity fallback is forbidden." }
                windowForGuard = checkNotNull(checkNotNull(dialog).window)
                val expected = if (id == "notification-content") {
                    setOf("Authentication failed", "Synthetic detailed message.")
                } else {
                    setOf(activity.getString(app.smallthings.email.legacy.ui.R.string.reply_action))
                }
                awaitTextFragments(capture, activity, checkNotNull(windowForGuard), expected)
                capture.captureDialog(activity, checkNotNull(dialog), id)
            } else {
                capture.captureActivity(activity, id)
            }
        } finally {
            try {
                capture.onMain {
                    try {
                        dialog?.dismiss()
                        if (VisualFixtureAdapter.sourceKind == "reference") {
                            renderer?.javaClass?.methods?.firstOrNull {
                                it.name == "disposeComposition" && it.parameterCount == 0
                            }?.invoke(renderer)
                        }
                        (renderer as? AutoCloseable)?.close()
                    } finally {
                        if (!activity.isDestroyed) activity.setContentView(FrameLayout(activity))
                        activity.viewModelStore.clear()
                        activity.finish()
                    }
                }
            } finally {
                instrumentation.waitForIdleSync()
            }
        }
    }

    private val supportedIds: Set<String>
        get() = ServerVisualFixtures.ids + NotificationVisualFixtures.ids + ReaderVisualFixtures.ids + MessageRowVisualFixtures.ids + ExportVisualFixtures.ids

    private fun assertOnlySyntheticEditableText(capture: WindowCapture, owner: Activity, window: Window, expected: Set<String>) {
        if (RetainedWindowPrivacy.appliesToAccountSetup()) {
            check(expected == ServerVisualFixtures.permittedEditableValues)
            val state = RetainedWindowPrivacy.inspect(capture, owner, window)
            check(state.ready) { "Owned account setup fixture rejected: ${state.reason}; editableCount=${state.editableCount}." }
            return
        }
        check(withOwnedRoot(capture, owner, window) { root ->
            check(descendants(root).filter { it.isVisibleToUser && it.isEditable }.all {
                it.isShowingHintText || it.text.isNullOrEmpty() || it.text.toString() in expected
            }) { "Unexpected editable content; no screenshot is permitted." }
            true
        }) { "The retained synthetic Window is not ready." }
    }

    /** Resolve the retained Window identity before reading any accessibility content. */
    private fun withOwnedRoot(capture: WindowCapture, owner: Activity, window: Window,
        block: (AccessibilityNodeInfo) -> Boolean): Boolean {
        val identity = capture.onMain {
            check(owner.packageName == VisualFixtureAdapter.expectedPackage &&
                owner.applicationInfo.uid == android.os.Process.myUid())
            IsolatedVisualDisplay.checkActivity(owner)
            val decor = window.decorView
            if (owner.isFinishing || owner.isDestroyed || !decor.isAttachedToWindow ||
                !decor.hasWindowFocus() || decor.windowToken == null) null
            else decor.createAccessibilityNodeInfo()?.windowId?.takeIf { it >= 0 }?.let { it to decor.windowToken }
        } ?: return false
        val root = (if (IsolatedVisualDisplay.isActive()) {
            IsolatedVisualDisplay.ownedRoot(capture.automation, owner, window.decorView)
        } else capture.automation.rootInActiveWindow) ?: return false
        if (descendants(root).any { it.packageName?.toString() != VisualFixtureAdapter.expectedPackage ||
                it.windowId != identity.first }) return false
        val result = block(root)
        check(capture.onMain {
            IsolatedVisualDisplay.checkActivity(owner)
            !owner.isFinishing && !owner.isDestroyed && window.decorView.isAttachedToWindow &&
                window.decorView.hasWindowFocus() && window.decorView.windowToken == identity.second &&
                window.decorView.createAccessibilityNodeInfo()?.windowId == identity.first
        }) { "Synthetic Window changed during accessibility inspection." }
        return result
    }

    private fun descendants(root: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(root)
        for (index in 0 until root.childCount) root.getChild(index)?.let { yieldAll(descendants(it)) }
    }

    private fun awaitTextFragments(capture: WindowCapture, owner: Activity, window: Window, expected: Set<String>) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (withOwnedRoot(capture, owner, window) { root ->
                val texts = descendants(root).filter { it.isVisibleToUser }
                    .flatMap { sequenceOf(it.text?.toString().orEmpty(), it.contentDescription?.toString().orEmpty()) }
                    .toList()
                expected.all { fragment -> texts.any { fragment in it } }
            }) return
            SystemClock.sleep(100)
        }
        error("Synthetic source renderer content did not become ready.")
    }

    private fun awaitItems(capture: WindowCapture, renderer: View, expectedCount: Int) {
        fun views(view: View): Sequence<View> = sequence {
            yield(view)
            if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(views(view.getChildAt(index)))
        }
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (capture.onMain {
                views(renderer).filterIsInstance<RecyclerView>().any { it.adapter?.itemCount == expectedCount && it.childCount > 0 }
            }) return
            SystemClock.sleep(100)
        }
        error("Synthetic production adapter rows did not render.")
    }

    private fun awaitLayout(capture: WindowCapture, root: View) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (capture.onMain { root.isAttachedToWindow && root.isLaidOut && root.width > 0 && root.height > 0 }) {
                // Production text wrapping/adapter updates can request a second layout.
                SystemClock.sleep(250)
                return
            }
            SystemClock.sleep(100)
        }
        error("Synthetic production renderer did not attach and lay out.")
    }
}
