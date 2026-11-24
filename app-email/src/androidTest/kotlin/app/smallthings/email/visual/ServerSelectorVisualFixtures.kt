package app.smallthings.email.visual

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import androidx.fragment.app.FragmentActivity

/**
 * Opens the actual production selector on an already attached static server fixture.
 * The Reverb fork uses inline segments for two/three options and dropdowns for longer lists.
 * Capture actual rendered controls; historical reference menus are not pixel-equivalence targets.
 */
internal object ServerSelectorVisualFixtures {
    enum class CaptureKind { ACTIVITY, OWNED_WINDOW }

    val ids = setOf(
        "server-incoming-protocol-selector",
        "server-incoming-security-selector",
        "server-incoming-authentication-selector",
        "server-outgoing-security-selector",
        "server-outgoing-authentication-selector",
    )

    fun baseFixtureId(id: String): String {
        require(id in ids)
        return if (id.startsWith("server-incoming-")) "server-incoming" else "server-outgoing"
    }

    /** Must run on the instrumentation thread, after the static renderer has settled. */
    fun open(owner: FragmentActivity, id: String, capture: WindowCapture): Session {
        check(Build.VERSION.SDK_INT >= 34)
        require(id in ids)
        VisualFixtureAdapter.assertEmptyFixture(owner)
        val label = string(owner, when {
            "-protocol-" in id -> "account_server_settings_protocol_type_label"
            "-security-" in id -> "account_server_settings_security_label"
            else -> "account_server_settings_authentication_label"
        })
        val options = options(owner, id)
        // The actual current production selector selects this modality from option cardinality.
        // Validate its rendered labels below; do not substitute a popup for inline controls.
        val inline = VisualFixtureAdapter.sourceKind == "fork" && options.size <= 2
        val before = capture.onMain {
            assertOwner(owner, owner.window.decorView)
            check(owner.window.decorView.hasWindowFocus())
            WindowInspector.getGlobalWindowViews().toList()
        }
        // Accessibility actions are scoped to the retained synthetic Activity. No injected input.
        openLabel(owner, label, capture, activate = !inline, expectedOptions = options)
        if (inline) {
            val session = Session(owner, owner.window.decorView, options, capture, CaptureKind.ACTIVITY, label)
            session.assertReady()
            return session
        }
        val deadline = SystemClock.uptimeMillis() + 5_000
        var result: View? = null
        while (SystemClock.uptimeMillis() < deadline && result == null) {
            result = capture.onMain {
                val added = WindowInspector.getGlobalWindowViews().filter { candidate ->
                    before.none { it === candidate } && candidate.isAttachedToWindow &&
                        candidate.hasWindowFocus() && activityOf(candidate.context) === owner
                }
                check(added.size <= 1) { "More than one new fixture window appeared." }
                added.singleOrNull()
            }
            if (result == null) SystemClock.sleep(25)
        }
        val session = Session(owner, checkNotNull(result) { "Production selector did not open an owned window." },
            options, capture, CaptureKind.OWNED_WINDOW, label)
        try {
            session.assertReady()
            return session
        } catch (failure: Throwable) {
            try { session.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    class Session internal constructor(
        private val owner: FragmentActivity,
        val decor: View,
        private val expectedOptions: Set<String>,
        private val capture: WindowCapture,
        val captureKind: CaptureKind,
        private val selectorLabel: String,
    ) : AutoCloseable {
        fun assertReady() {
            VisualFixtureAdapter.assertEmptyFixture(owner)
            capture.onMain {
                assertOwner(owner, decor)
                check(WindowInspector.getGlobalWindowViews().any { it === decor })
                check(decor.rootView === decor)
                check((decor === owner.window.decorView) == (captureKind == CaptureKind.ACTIVITY))
                check(decor.hasWindowFocus() && decor.width > 0 && decor.height > 0)
            }
            val deadline = SystemClock.uptimeMillis() + 5_000
            do {
                val labels = withActiveRoot(owner, capture, decor, ::visibleLabels)
                val hasLabel = captureKind == CaptureKind.OWNED_WINDOW || selectorLabel in labels
                if (hasLabel && labels.containsAll(expectedOptions)) {
                    capture.onMain { assertOwner(owner, decor); check(decor.hasWindowFocus()) }
                    return
                }
                SystemClock.sleep(25)
            } while (SystemClock.uptimeMillis() < deadline)
            error("Production selector options did not become accessible; no capture is permitted.")
        }

        override fun close() {
            // Inline selectors have no child window to dismiss and must never dispatch Back.
            if (captureKind == CaptureKind.ACTIVITY) return
            if (capture.onMain { !decor.isAttachedToWindow }) return
            capture.onMain {
                assertOwner(owner, decor)
                check(decor.hasWindowFocus()) { "Focus changed; no dismissal input was dispatched." }
                // Deliver only to this retained root. Never issue global Back or input injection.
                IsolatedVisualDisplay.beforeLocalInput(owner, decor)
                val down = decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
                val up = decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
                check(down || up) { "Owned selector did not accept Back; caller must finish its host." }
            }
            val deadline = SystemClock.uptimeMillis() + 2_000
            while (SystemClock.uptimeMillis() < deadline) {
                if (capture.onMain { !decor.isAttachedToWindow &&
                    WindowInspector.getGlobalWindowViews().none { it === decor } }) return
                SystemClock.sleep(25)
            }
            error("Owned selector did not dismiss; caller must finish its host.")
        }
    }

    private fun openLabel(
        owner: FragmentActivity,
        label: String,
        capture: WindowCapture,
        activate: Boolean,
        expectedOptions: Set<String>,
    ) {
        repeat(8) {
            capture.onMain {
                assertOwner(owner, owner.window.decorView)
                check(owner.window.decorView.hasWindowFocus())
            }
            val ready = withActiveRoot(owner, capture) { root ->
                if (!activate) {
                    val labels = visibleLabels(root)
                    label in labels && labels.containsAll(expectedOptions)
                } else {
                    visit(root) { node ->
                        if (node.isVisibleToUser && (matchesLabel(node.text, label) ||
                            matchesLabel(node.contentDescription, label) || matchesLabel(node.hintText, label))
                        ) clickNearest(node, owner) else false
                    }
                }
            }
            if (ready) return
            val scrolled = withActiveRoot(owner, capture) { root ->
                // Find the largest actual scroll container, avoiding editable field scrolling.
                var best: AccessibilityNodeInfo? = null
                var bestArea = -1L
                try {
                    visit(root) { node ->
                        if (node.isVisibleToUser && node.isScrollable && !node.isEditable &&
                            node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD }) {
                            val bounds = Rect()
                            node.getBoundsInScreen(bounds)
                            val area = bounds.width().toLong() * bounds.height()
                            if (area > bestArea) {
                                best?.recycle()
                                best = AccessibilityNodeInfo.obtain(node)
                                bestArea = area
                            }
                        }
                        false
                    }
                    best?.let {
                        IsolatedVisualDisplay.beforeSemanticInput(owner, owner.window.decorView, it)
                        it.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    } == true
                } finally {
                    best?.recycle()
                }
            }
            check(scrolled) { "Actual selector label was not reachable in the synthetic form." }
            SystemClock.sleep(150)
        }
        error("Actual selector label did not become reachable.")
    }

    private fun visibleLabels(root: AccessibilityNodeInfo): Set<String> = buildSet {
        visit(root) { node ->
            if (node.isVisibleToUser) {
                listOf(node.text, node.contentDescription, node.hintText).forEach { value ->
                    value?.toString()?.let { label ->
                        add(label)
                        label.lineSequence().map(String::trim).filter(String::isNotEmpty).forEach(::add)
                    }
                }
            }
            false
        }
    }

    private fun matchesLabel(value: CharSequence?, label: String): Boolean =
        value?.toString()?.lineSequence()?.any { it.trim() == label } == true

    private fun clickNearest(node: AccessibilityNodeInfo, owner: FragmentActivity): Boolean {
        var current: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
        try {
            repeat(6) {
                val item = current ?: return false
                check(item.packageName?.toString() == owner.packageName)
                if (item.isEnabled && item.isClickable &&
                    item.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }) {
                    IsolatedVisualDisplay.beforeSemanticInput(owner, owner.window.decorView, item)
                    return item.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                current = item.parent
                item.recycle()
            }
            return false
        } finally {
            current?.recycle()
        }
    }

    private fun <T> withActiveRoot(
        owner: FragmentActivity,
        capture: WindowCapture,
        decor: View = owner.window.decorView,
        block: (AccessibilityNodeInfo) -> T,
    ): T {
        val root = checkNotNull(if (IsolatedVisualDisplay.isActive()) {
            IsolatedVisualDisplay.ownedRoot(capture.automation, owner, decor)
        } else capture.automation.rootInActiveWindow)
        try {
            check(root.packageName?.toString() == owner.packageName) {
                "Foreground changed; no external accessibility tree is traversed."
            }
            return block(root)
        } finally {
            root.recycle()
        }
    }

    private fun visit(node: AccessibilityNodeInfo, action: (AccessibilityNodeInfo) -> Boolean): Boolean {
        if (action(node)) return true
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            try {
                if (visit(child, action)) return true
            } finally {
                child.recycle()
            }
        }
        return false
    }

    private fun assertOwner(owner: Activity, decor: View) {
        check(!owner.isFinishing && !owner.isDestroyed)
        check(decor.context.packageName == owner.packageName)
        check(decor === owner.window.decorView || activityOf(decor.context) === owner)
        check(decor.isAttachedToWindow && decor.isShown && decor.windowVisibility == View.VISIBLE)
        check(decor.windowToken != null)
    }

    private fun activityOf(context: Context): Activity? {
        var current = context
        val visited = mutableSetOf<Context>()
        while (current is ContextWrapper && current !is Activity && visited.add(current)) {
            current = current.baseContext
        }
        return current as? Activity
    }

    private fun options(owner: Activity, id: String): Set<String> = when {
        "-protocol-" in id -> setOf("IMAP", "POP3")
        "-security-" in id -> setOf("none", "start_tls", "ssl").mapTo(mutableSetOf()) {
            string(owner, "account_server_settings_connection_security_" + it)
        }
        else -> buildSet {
            if ("-outgoing-" in id) add(string(owner, "account_server_settings_authentication_none"))
            for (suffix in listOf("password_cleartext", "password_encrypted", "client_certificate", "client_oauth")) {
                add(string(owner, "account_server_settings_authentication_" + suffix))
            }
        }
    }

    private fun string(owner: Activity, name: String): String {
        val resource = owner.resources.getIdentifier(name, "string", owner.packageName)
        check(resource != 0) { "Production selector resource is missing." }
        return owner.getString(resource)
    }
}
