package app.smallthings.email.visual

import android.app.Activity
import android.graphics.Rect
import android.os.Process
import android.text.InputType
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.webkit.WebView
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.preference.PreferenceFragmentCompat
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.json.JSONObject
import smallthingz.ui.text.view.ParagraphView
import smallthingz.ui.components.NativeMaterialButtonView

/** Strict retained inspection for named native fixtures on an app-owned private display. */
internal object RetainedWindowPrivacy {
    data class State(val reason: String, val editableCount: Int = 0) {
        val ready: Boolean get() = reason == "ready"
    }

    private fun fixture(): String? = InstrumentationRegistry.getArguments().getString("visualFixture")
    private fun isolatedFork(): Boolean = IsolatedVisualDisplay.isActive() && VisualFixtureAdapter.sourceKind == "fork"
    fun appliesToSettings(): Boolean = isolatedFork() && fixture() in setOf("settings-display", "settings-interaction")
    fun appliesToAccountSetup(): Boolean = isolatedFork() && fixture() in setOf("oauth-google-signin", "setup-email-entry")

    fun inspect(capture: WindowCapture, owner: Activity, window: Window): State = capture.onMain {
        check(appliesToSettings() || appliesToAccountSetup())
        val id = checkNotNull(fixture())
        val accountSetup = appliesToAccountSetup()
        val entry = id == "setup-email-entry"
        val args = InstrumentationRegistry.getArguments()
        check(args.getString("visualFixtureScope") == if (accountSetup) "synthetic-renderer" else "empty-visual-install")
        val expected = VisualFixtureAdapter.expectedPackage
        check(window === owner.window && owner.packageName == expected && owner.applicationInfo.uid == Process.myUid())
        check(!owner.isFinishing && !owner.isDestroyed)
        val decor = window.decorView
        check(decor.context.packageName == expected)
        if (ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(owner) != Stage.RESUMED ||
            !decor.isAttachedToWindow || !decor.isShown || !decor.hasWindowFocus() ||
            decor.windowVisibility != View.VISIBLE || decor.width <= 0 || decor.height <= 0 || decor.windowToken == null
        ) return@onMain State("owned-window-not-ready")
        checkRoute(owner, decor, id)
        val before = checkNotNull(IsolatedVisualDisplay.snapshot(owner, decor))
        val windowId = JSONObject(before).getInt("windowId")
        check(windowId >= 0)
        val token = checkNotNull(decor.windowToken)
        val displayId = checkNotNull(decor.display).displayId
        val permitted = if (accountSetup && !entry) ServerVisualFixtures.permittedEditableValues else emptySet()
        val googleLabel = if (accountSetup) owner.getString(
            app.smallthings.email.compat.feature.account.oauth.R.string.account_oauth_sign_in_with_google_button,
        ) else null
        val expectedButton = if (entry) owner.getString(
            app.smallthings.email.compat.feature.account.common.R.string.account_common_button_next,
        ) else googleLabel
        var buttonVisible = !accountSetup
        var emailEditorVisible = !entry
        var editableCount = 0
        for (view in views(decor).filter { it.isShown }) {
            check(view.isAttachedToWindow && view.rootView === decor && view.windowToken == token &&
                view.display?.displayId == displayId && view.context.packageName == expected)
            if (view is WebView || view is SurfaceView || view is TextureView ||
                view.accessibilityNodeProvider != null || (view.onCheckIsTextEditor() && view !is TextView)
            ) return@onMain State("unsupported-owned-editor-host", editableCount)
            val node = view.createAccessibilityNodeInfo()
            try {
                if (node != null) check(node.packageName?.toString() == expected && node.windowId == windowId)
                val textView = view as? TextView
                val editable = textView?.editableText != null || textView?.keyListener != null ||
                    view.onCheckIsTextEditor() || node?.isEditable == true
                if (editable) {
                    editableCount++
                    if (textView == null) return@onMain State("unsupported-owned-editor-host", editableCount)
                    val value = textView.text?.toString().orEmpty()
                    if (value.isNotEmpty() && value !in permitted) return@onMain State("nonblank-owned-editor", editableCount)
                    if (entry && fullyVisible(view) &&
                        textView.inputType and InputType.TYPE_MASK_VARIATION == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                    ) emailEditorVisible = true
                }
                if (accountSetup) {
                    val text = when (view) {
                        is TextView -> view.text?.toString()
                        is ParagraphView -> view.getText()
                        else -> null
                    }
                    val labels = listOf(text, node?.text?.toString(), node?.contentDescription?.toString())
                    if (entry && googleLabel in labels) return@onMain State("unexpected-google-entry-action", editableCount)
                    if (fullyVisible(view) && expectedButton in labels) {
                        var candidate: View? = view
                        while (candidate != null && candidate !== decor) {
                            if (candidate is NativeMaterialButtonView &&
                                candidate.isEnabled && fullyVisible(candidate)
                            ) buttonVisible = true
                            candidate = candidate.parent as? View
                        }
                    }
                }
            } finally {
                node?.recycle()
            }
        }
        check(window.decorView === decor && before == IsolatedVisualDisplay.snapshot(owner, decor)) {
            "Owned fixture Window changed during retained inspection."
        }
        check(ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(owner) == Stage.RESUMED)
        checkRoute(owner, decor, id)
        State(if (!buttonVisible) "account-action-not-ready" else if (!emailEditorVisible)
            "email-editor-not-ready" else "ready", editableCount)
    }

    private fun checkRoute(owner: Activity, decor: View, id: String) {
        if (id == "oauth-google-signin" || id == "setup-email-entry") {
            check(owner.javaClass.name == "app.smallthings.email.visual.VisualFixtureActivity")
            val tag = if (id == "setup-email-entry") "SetupEmailEntryFixture" else "AccountOAuthContent"
            check(views(decor).any { it.isShown && it.tag == tag })
            return
        }
        val key = when (id) {
            "settings-display" -> "display_preferences"
            "settings-interaction" -> "interaction_preferences"
            else -> error("Unsupported retained settings fixture.")
        }
        val manager = (owner as? FragmentActivity)?.supportFragmentManager ?: error("Missing settings owner.")
        fun fragments(current: FragmentManager): List<Fragment> =
            current.fragments.filter { it.isAdded }.flatMap { listOf(it) + fragments(it.childFragmentManager) }
        check(fragments(manager).filterIsInstance<PreferenceFragmentCompat>().single { it.isVisible }
            .preferenceScreen.key == key)
    }

    private fun fullyVisible(view: View): Boolean {
        val bounds = Rect()
        return view.isShown && view.width > 0 && view.height > 0 &&
            view.getGlobalVisibleRect(bounds) && bounds.width() == view.width && bounds.height() == view.height
    }

    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(views(view.getChildAt(index)))
    }
}
