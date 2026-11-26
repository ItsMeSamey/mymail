package app.smallthings.email.visual

import android.app.Activity
import android.app.Dialog
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.Window
import android.view.accessibility.AccessibilityNodeInfo
import android.view.autofill.AutofillManager
import android.view.inputmethod.InputMethodManager
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in, account-free real-screen captures. This test does not create or delete accounts. */
@RunWith(AndroidJUnit4::class)
class WindowCaptureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun captureSelectedFixture(): Unit = IsolatedVisualDisplay.runIfRequested {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("Visual capture is opt-in.", arguments.getString("visualCapture") == "true")
        check(arguments.getString("visualFixtureScope") == "empty-visual-install") {
            "Explicit empty-visual-install fixture scope is required."
        }
        check(!arguments.getString("visualSourceRevision").isNullOrBlank()) { "Record the exact source fingerprint." }
        val fixture = checkNotNull(arguments.getString("visualFixture")) { "Select one named fixture." }
        val spec = fixtureSpec(fixture)
        VisualFixtureAdapter.assertEmptyFixture(instrumentation.targetContext)

        var activityForGuard: Activity? = null
        var windowForGuard: Window? = null
        lateinit var capture: WindowCapture
        capture = WindowCapture(instrumentation) {
            VisualFixtureAdapter.assertEmptyFixture(instrumentation.targetContext)
            assertBlankEditableFields(capture, checkNotNull(activityForGuard), checkNotNull(windowForGuard))
            if (fixture == "import-results") check(capture.onMain { ImportResultsFixture.isApplied(checkNotNull(activityForGuard)) })
        }
        val intent = Intent().apply {
            component = ComponentName(VisualFixtureAdapter.expectedPackage, spec.activityClass)
            spec.route?.let { data = android.net.Uri.parse(it) }
            if (spec.preferenceRoot != null && VisualFixtureAdapter.sourceKind == "fork") {
                putExtra("preference_root", spec.preferenceRoot)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        val activity = IsolatedVisualDisplay.startActivity(intent)
        activityForGuard = activity
        var dialog: Dialog? = null
        var inputGuard: AutoCloseable? = null
        try {
            capture.onMain {
                check(activity.packageName == VisualFixtureAdapter.expectedPackage)
                activity.window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                activity.getSystemService(AutofillManager::class.java)?.cancel()
                activity.getSystemService(InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
                activity.currentFocus?.clearFocus()
            }
            if (spec.preferenceRoot != null) {
                if (VisualFixtureAdapter.sourceKind == "reference") {
                    clickResource(capture, activity, checkNotNull(spec.preferenceLabel))
                }
                await("Requested settings leaf did not open.") {
                    capture.onMain {
                        fragments(activity).filterIsInstance<PreferenceFragmentCompat>()
                            .any { it.isVisible && it.preferenceScreen?.key == spec.preferenceRoot }
                    }
                }
            }
            when (fixture) {
                "welcome" -> awaitResource(capture, activity, "onboarding_welcome_start_button")
                "setup-blank" -> await("Blank account email editor did not appear.") {
                    withTargetRoot(capture, activity, activity.window) { root -> descendants(root).any { it.isVisibleToUser && it.isEditable } }
                }
                "settings-main" -> {
                    awaitFragment(capture, activity, ".ui.settings.SettingsListFragment")
                    if (VisualFixtureAdapter.sourceKind == "fork") {
                        awaitResource(capture, activity, "settings_theme_label")
                        awaitResource(capture, activity, "search_action")
                    }
                }
                "import-overview", "import-results" -> {
                    awaitFragment(capture, activity, ".ui.settings.SettingsListFragment")
                    clickResource(capture, activity, "settings_import_title")
                    awaitFragment(capture, activity, ".feature.settings.import.ui.SettingsImportFragment")
                    awaitResource(capture, activity, "settings_import_pick_document_button")
                    if (fixture == "import-results") {
                        inputGuard = capture.onMain { ImportResultsFixture.bind(activity) }
                        await("Synthetic import result rows did not bind.") {
                            capture.onMain { ImportResultsFixture.isApplied(activity) }
                        }
                    }
                }
                "export-overview" -> {
                    awaitFragment(capture, activity, ".ui.settings.SettingsListFragment")
                    clickResource(capture, activity, "settings_export_title")
                    awaitFragment(capture, activity, ".ui.settings.export.SettingsExportFragment")
                }
                "settings-theme-dialog" -> {
                    clickResource(capture, activity, "settings_theme_label")
                    await("Production theme preference dialog did not open.") {
                        dialog = capture.onMain {
                            fragments(activity).filterIsInstance<DialogFragment>()
                                .mapNotNull { it.dialog }.singleOrNull { it.isShowing }
                        }
                        dialog != null
                    }
                }
            }
            if (VisualFixtureAdapter.sourceKind == "fork" && fixture in setOf("settings-display", "settings-interaction")) {
                capture.onMain {
                    val fragment = fragments(activity).filterIsInstance<PreferenceFragmentCompat>()
                        .single { it.isVisible && it.preferenceScreen.key == spec.preferenceRoot }
                    val expected = if (fixture == "settings-display") {
                        listOf("drawerExpandAllFolder")
                    } else {
                        listOf("swipe_action_right", "swipe_action_left", "privacy_incognito_keyboard", "notification_actions_settings")
                    }
                    for (key in expected) check(fragment.findPreference<Preference>(key) != null) {
                        "Missing current settings control: $key"
                    }
                    if (fixture == "settings-display") check(fragment.findPreference<Preference>("theme") == null)
                    for (key in retiredGlobalKeys) check(fragment.findPreference<Preference>(key) == null) {
                        "Retired global settings control remains: $key"
                    }
                }
            }
            // Reapply the local-only keyboard policy after navigation. Do not alter persistent preferences.
            capture.onMain {
                activity.getSystemService(InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
            }
            val retainedWindow = capture.onMain { dialog?.window ?: activity.window }
            windowForGuard = retainedWindow
            awaitOwnedWindowPrivacyReady(capture, activity, retainedWindow)
            if (dialog != null) {
                capture.captureDialog(activity, checkNotNull(dialog), fixture)
            } else {
                capture.captureActivity(activity, fixture)
            }
        } finally {
            capture.onMain {
                dialog?.dismiss()
                inputGuard?.close()
                activity.finish()
            }
        }
    }

    private data class FixtureSpec(
        val activityClass: String,
        val route: String? = null,
        val preferenceRoot: String? = null,
        val preferenceLabel: String? = null,
    )

    private fun fixtureSpec(id: String): FixtureSpec = when (id) {
        "welcome" -> FixtureSpec(VisualFixtureAdapter.launcherActivity, "app://onboarding")
        "setup-blank" -> FixtureSpec(VisualFixtureAdapter.launcherActivity, "app://account/setup")
        "settings-main", "import-overview", "import-results", "export-overview" -> FixtureSpec(VisualFixtureAdapter.settingsActivity)
        "settings-display" -> general("display_preferences", "display_preferences")
        "settings-theme-dialog" -> {
            check(VisualFixtureAdapter.sourceKind == "reference") {
                "The fork uses the requested native theme selector; the original dialog is reference-only."
            }
            general("display_preferences", "display_preferences")
        }
        "settings-interaction" -> general("interaction_preferences", "interaction_preferences")
        "settings-notifications" -> {
            check(VisualFixtureAdapter.sourceKind == "reference") {
                "Notification customization is now in Interaction settings."
            }
            general("notification_preferences", "notifications_title")
        }
        "settings-network" -> {
            check(VisualFixtureAdapter.sourceKind == "reference") { "Network settings were removed from the fork." }
            general("network_preferences", "network_preferences")
        }
        "settings-privacy" -> {
            check(VisualFixtureAdapter.sourceKind == "reference") {
                "Use the owned mailbox privacy fixture; Incognito keyboard is global in Interaction settings."
            }
            general("privacy_preferences", "privacy_preferences")
        }
        "settings-debug" -> general("debug_preferences", "debug_preferences")
        else -> error(
            "Fixture '$id' is not implemented. Server/OAuth/mail/notification fixtures require explicit synthetic adapters.",
        )
    }

    private val retiredGlobalKeys = listOf(
        "show_starred_count", "messagelist_stars", "messageview_fixedwidth_font", "messageview_body_content_type",
        "privacy_hide_useragent", "privacy_hide_timezone", "client_id_preset_key",
        "quiet_time_enabled", "disable_notifications_during_quiet_time", "quiet_time_starts", "quiet_time_ends",
        "lock_screen_notification_visibility", "notification_summary_delete", "notification_show_contact_picture",
    )

    private fun general(key: String, label: String) =
        FixtureSpec(VisualFixtureAdapter.generalSettingsActivity, preferenceRoot = key, preferenceLabel = label)

    private fun awaitFragment(capture: WindowCapture, activity: Activity, suffix: String) {
        await("Requested production fragment did not open.") {
            capture.onMain { fragments(activity).any { it.isVisible && it.javaClass.name.endsWith(suffix) } }
        }
    }

    private fun fragments(activity: Activity): List<Fragment> {
        val manager = (activity as? FragmentActivity)?.supportFragmentManager ?: return emptyList()
        fun visit(current: FragmentManager): List<Fragment> =
            current.fragments.filter { it.isAdded }.flatMap { listOf(it) + visit(it.childFragmentManager) }
        return visit(manager)
    }

    private fun resourceText(name: String): String {
        val context = instrumentation.targetContext
        val id = context.resources.getIdentifier(name, "string", context.packageName)
        check(id != 0) { "Missing fixture resource: $name" }
        return context.getString(id)
    }

    private fun awaitResource(capture: WindowCapture, owner: Activity, resource: String) {
        val text = resourceText(resource)
        await("Expected fixture control did not appear: $resource") {
            withTargetRoot(capture, owner, owner.window) { root ->
                descendants(root).any { it.isVisibleToUser && (it.text?.toString() == text || it.contentDescription?.toString() == text) }
            }
        }
    }

    private fun clickResource(capture: WindowCapture, owner: Activity, resource: String) {
        val text = resourceText(resource)
        repeat(8) {
            VisualFixtureAdapter.assertEmptyFixture(instrumentation.targetContext)
            val clicked = withTargetRoot(capture, owner, owner.window) { root ->
                val node = descendants(root).firstOrNull {
                    it.isVisibleToUser && (it.text?.toString() == text || it.contentDescription?.toString() == text)
                }
                var target = node
                while (target != null && target.packageName?.toString() == VisualFixtureAdapter.expectedPackage) {
                    if (target.isClickable) {
                        IsolatedVisualDisplay.beforeSemanticInput(owner, owner.window.decorView, target)
                        return@withTargetRoot target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }
                    target = target.parent
                }
                false
            }
            if (clicked) {
                instrumentation.waitForIdleSync()
                return
            }
            val scrolled = withTargetRoot(capture, owner, owner.window) { root ->
                val target = descendants(root).firstOrNull { it.isVisibleToUser && it.isScrollable }
                    ?: return@withTargetRoot false
                IsolatedVisualDisplay.beforeSemanticInput(owner, owner.window.decorView, target)
                target.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            }
            if (!scrolled) SystemClock.sleep(100) else SystemClock.sleep(150)
        }
        error("Could not activate fixture control: $resource")
    }

    private data class PrivacyState(val reason: String, val editableCount: Int = 0) {
        val ready: Boolean get() = reason == "ready"
    }

    private fun awaitOwnedWindowPrivacyReady(capture: WindowCapture, owner: Activity, window: Window) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        var state = PrivacyState("not-sampled")
        while (SystemClock.uptimeMillis() < deadline) {
            VisualFixtureAdapter.assertEmptyFixture(instrumentation.targetContext)
            state = inspectWindowPrivacy(capture, owner, window)
            check(state.reason != "nonblank-owned-editor") {
                "Fixture privacy rejected: ${state.reason}; editableCount=${state.editableCount}."
            }
            if (state.ready) return
            SystemClock.sleep(100)
        }
        error("Fixture window readiness failed: ${state.reason}; editableCount=${state.editableCount}.")
    }

    private fun assertBlankEditableFields(capture: WindowCapture, owner: Activity, window: Window) {
        val state = inspectWindowPrivacy(capture, owner, window)
        check(state.ready) {
            "Fixture privacy rejected: ${state.reason}; editableCount=${state.editableCount}."
        }
    }

    /** Never inspect node text until the selected root matches the retained fixture Window/display. */
    private fun inspectWindowPrivacy(capture: WindowCapture, owner: Activity, window: Window): PrivacyState {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Privacy checks must run off main." }
        if (RetainedWindowPrivacy.appliesToSettings()) {
            val state = RetainedWindowPrivacy.inspect(capture, owner, window)
            return PrivacyState(state.reason, state.editableCount)
        }
        val expected = VisualFixtureAdapter.expectedPackage
        val windowId = capture.onMain {
            check(owner.packageName == expected && owner.applicationInfo.uid == android.os.Process.myUid()) {
                "Fixture owner identity changed."
            }
            check(!owner.isFinishing && !owner.isDestroyed) { "Fixture owner ended." }
            val decor = window.decorView
            check(decor.context.packageName == expected) { "Fixture Window package changed." }
            if (ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(owner) != Stage.RESUMED ||
                !decor.isAttachedToWindow || !decor.isShown || decor.windowVisibility != View.VISIBLE ||
                !decor.hasWindowFocus() || decor.width <= 0 || decor.height <= 0 || decor.windowToken == null
            ) null else decor.createAccessibilityNodeInfo()?.windowId?.takeIf { it >= 0 }
        } ?: return PrivacyState("owned-window-not-ready")
        val root = (if (IsolatedVisualDisplay.isActive()) {
            IsolatedVisualDisplay.ownedRoot(capture.automation, owner, window.decorView)
        } else capture.automation.rootInActiveWindow) ?: return PrivacyState("owned-root-missing")
        if (root.packageName?.toString() != expected) return PrivacyState("active-root-not-owned")
        if (root.windowId != windowId) return PrivacyState("active-root-window-mismatch")
        var editableCount = 0
        for (node in descendants(root)) {
            if (node.packageName?.toString() != expected || node.windowId != windowId) {
                return PrivacyState("descendant-identity-mismatch", editableCount)
            }
            if (node.isVisibleToUser && node.isEditable) {
                editableCount++
                if (!node.isShowingHintText && !node.text.isNullOrEmpty()) {
                    return PrivacyState("nonblank-owned-editor", editableCount)
                }
            }
        }
        // Accessibility retrieval can outlive a focus transition. Recheck the retained Window,
        // then let WindowCapture's independent before/after frame guards protect publication.
        val stillOwned = capture.onMain {
            !owner.isFinishing && !owner.isDestroyed &&
                ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(owner) == Stage.RESUMED &&
                window.decorView.isAttachedToWindow && window.decorView.hasWindowFocus() &&
                window.decorView.createAccessibilityNodeInfo()?.windowId == windowId
        }
        return PrivacyState(if (stillOwned) "ready" else "owned-window-changed", editableCount)
    }

    private fun withTargetRoot(capture: WindowCapture, owner: Activity, window: Window,
        block: (AccessibilityNodeInfo) -> Boolean): Boolean {
        val root = (if (IsolatedVisualDisplay.isActive()) {
            IsolatedVisualDisplay.ownedRoot(capture.automation, owner, window.decorView)
        } else capture.automation.rootInActiveWindow) ?: return false
        val windowId = capture.onMain { window.decorView.createAccessibilityNodeInfo()?.windowId }
        if (root.packageName?.toString() != VisualFixtureAdapter.expectedPackage || root.windowId != windowId) return false
        if (descendants(root).any { it.packageName?.toString() != VisualFixtureAdapter.expectedPackage ||
                it.windowId != windowId }) return false
        return block(root)
    }

    private fun descendants(root: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(root)
        for (index in 0 until root.childCount) {
            root.getChild(index)?.let { yieldAll(descendants(it)) }
        }
    }

    private fun await(message: String, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (predicate()) return
            SystemClock.sleep(100)
        }
        error(message)
    }
}
