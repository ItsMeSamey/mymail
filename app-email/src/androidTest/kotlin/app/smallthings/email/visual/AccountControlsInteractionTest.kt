package app.smallthings.email.visual

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.MotionEvent
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.preference.Preference
import androidx.core.view.descendants
import androidx.preference.TwoStatePreference
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsFragment
import app.smallthings.email.legacy.fragment.ConfirmationDialogFragment
import app.smallthings.email.legacy.ui.R
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.text.view.ParagraphView

@RunWith(AndroidJUnit4::class)
class AccountControlsInteractionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun exerciseAccountControls() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-account-controls")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        val id = checkNotNull(args.getString("visualFixture"))
        check(id in setOf("account-root-notifications", "account-avatar-editor", "account-avatar-dialogs", "account-quote-controls", "account-name-dialog"))
        VisualFixtureAdapter.assertIsolatedPackage(context)
        fun assertNoActivity() = instrumentation.runOnMainSync {
            check(Stage.values().filter { it != Stage.DESTROYED }.all { stage ->
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(stage).none { it.packageName == context.packageName }
            })
        }
        assertNoActivity()
        val session = HomeOverviewVisualFixtures.seed(context)
        try {
            IsolatedVisualDisplay.runIfRequested {
                val capture = WindowCapture(instrumentation, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                val intent = when (id) {
                    "account-avatar-editor" -> FeatureLauncherActivity.getIntent(context, FeatureLauncherTarget.AccountSettings(session.accountId))
                    "account-quote-controls" -> FeatureLauncherActivity.getIntent(context, FeatureLauncherTarget.AccountSendingMailSettings(session.accountId))
                    else -> Intent(context, AccountSettingsActivity::class.java).putExtra("accountUuid", session.accountId.toString())
                }
                val host = IsolatedVisualDisplay.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                fun captureSettled(name: String) {
                    try {
                        capture.captureActivity(host, name)
                    } catch (failure: IllegalStateException) {
                        if (failure.message != "Fixture pixels have not settled; no screenshot was saved.") throw failure
                        capture.captureActivity(host, name)
                    }
                }
                val manager = GlobalContext.get().get<LegacyAccountManager>()
                fun account() = checkNotNull(manager.findById(session.accountId))
                if (id == "account-root-notifications") {
                    val activity = host as AccountSettingsActivity
                    fun section(key: String) = await(key) {
                        capture.onMain { activity.supportFragmentManager.fragments.filterIsInstance<AccountSettingsFragment>()
                            .singleOrNull { it.isVisible && it.view != null && it.preferenceScreen?.key == key &&
                                it.listView.childCount > 0 && it.listView.isLaidOut } }
                    }
                    val main = section("main")
                    reveal(main, "general", capture)
                    captureSettled("account-root")
                    capture.onMain {
                        fun pref(key: String) = checkNotNull(main.findPreference<Preference>(key))
                        check(main.findPreference<Preference>("remove_account") == null)
                        check(main.findPreference<Preference>("mark_message_as_read_on_view") == null)
                        check(pref("composing").parent === pref("show_pictures_enum").parent)
                        check(pref("openpgp").parent === pref("account_client_identity").parent)
                        check(listOf("notifications", "manage_folders", "folders", "fetching_mail", "composing", "openpgp").all { pref(it).icon != null })
                        val remove = checkNotNull(host.findViewById<View>(R.id.delete_account))
                        val bounds = visibleBounds(remove)
                        check(bounds.centerX() > host.window.decorView.width / 2 && bounds.centerY() < host.window.decorView.height / 3)
                        tap(host, host.window.decorView, remove)
                    }
                    val dialog = await("retained account removal confirmation") {
                        capture.onMain {
                            main.parentFragmentManager.fragments.filterIsInstance<ConfirmationDialogFragment>()
                                .singleOrNull { it.activity === host && it.targetFragment === main }
                                ?.dialog?.takeIf { it.isShowing && it.window?.decorView?.hasWindowFocus() == true }
                        }
                    }
                    capture.captureDialog(host, dialog, "account-remove-confirmation")
                    capture.onMain {
                        val decor = checkNotNull(dialog.window).decorView
                        tap(host, decor, checkNotNull(label(decor, resourceLabel("cancel_action"))))
                    }
                    await("cancelled deletion") { capture.onMain { true.takeIf { host.window.decorView.hasWindowFocus() } } }
                    session.assertOwnedAccountsOnly()
                    reveal(main, "folders", capture)
                    captureSettled("account-sections")
                    val link = reveal(main, "notifications", capture)
                    capture.onMain {
                        IsolatedVisualDisplay.beforeLocalInput(host, host.window.decorView)
                        check(link.performClick())
                    }
                    val notifications = section("notifications")
                    val checkbox = capture.onMain { checkNotNull(notifications.findPreference<TwoStatePreference>("account_notify")) }
                    check(!account().isNotifyNewMail)
                    fun toggle(expected: Boolean) {
                        val row = reveal(notifications, "account_notify", capture)
                        capture.onMain {
                            IsolatedVisualDisplay.beforeLocalInput(host, host.window.decorView)
                            check(row.performClick())
                        }
                        await("stored notification setting and dependent rows") {
                            val saved = account().isNotifyNewMail
                            capture.onMain {
                                val positions = notifications.listView.adapter as PreferencePositionCallback
                                val dependents = listOf("account_notify_self", "account_notify_contacts_mail_only", "ignore_chat_messages")
                                true.takeIf { saved == expected && checkbox.isChecked == expected &&
                                    positions.getPreferenceAdapterPosition("account_notify_sync") >= 0 &&
                                    dependents.all { (positions.getPreferenceAdapterPosition(it) >= 0) == expected } }
                            }
                        }
                    }
                    try {
                        toggle(true)
                    } finally {
                        if (capture.onMain { checkbox.isChecked }) toggle(false)
                    }
                    session.assertOwnedAccountsOnly()
                } else if (id == "account-name-dialog") {
                    val activity = host as AccountSettingsActivity
                    val fragment = await("account name row host") { capture.onMain {
                        activity.supportFragmentManager.fragments.filterIsInstance<AccountSettingsFragment>()
                            .singleOrNull { it.isVisible && it.findPreference<Preference>("account_description") != null }
                    } }
                    val original = account().profile.name
                    val draft = "QA mailbox renamed"
                    val cancel = resourceLabel("cancel_action")
                    val okay = resourceLabel("okay_action")
                    fun open(): Pair<View, EditText> {
                        val row = reveal(fragment, "account_description", capture)
                        capture.onMain { tap(host, host.window.decorView, row) }
                        val sheet = popup(host, capture)
                        val editor = await("account name editor") { capture.onMain {
                            (sheet as ViewGroup).descendants.filterIsInstance<EditText>().singleOrNull { it.isShown && it.isLaidOut }
                        } }
                        return sheet to editor
                    }
                    fun close(sheet: View, action: String) {
                        val button = await(action) { capture.onMain { label(sheet, action) } }
                        capture.onMain { tap(host, sheet, button) }
                        await("account name sheet closed") { capture.onMain { true.takeIf {
                            !sheet.isAttachedToWindow && host.window.decorView.hasWindowFocus()
                        } } }
                    }
                    val (first, editor) = open()
                    capture.onMain {
                        check(editor.text.toString() == original)
                        IsolatedVisualDisplay.beforeLocalInput(host, first)
                        editor.isCursorVisible = false
                        editor.setText("   ")
                    }
                    val error = context.getString(R.string.account_settings_account_name_error, 254)
                    await("account name validation") { capture.onMain {
                        true.takeIf { editor.error?.toString() == error || label(first, error) != null }
                    } }
                    val dialog = capture.onMain {
                        val owner = activity.supportFragmentManager.findFragmentByTag("account_preference_dialog")
                            as androidx.fragment.app.DialogFragment
                        owner.requireDialog().also { check(it.window?.decorView === first) }
                    }
                    capture.captureDialog(host, dialog, "account-name-validation")
                    capture.onMain { editor.setText(draft) }
                    capture.captureDialog(host, dialog, "account-name-editor")
                    close(first, cancel)
                    check(account().profile.name == original)
                    val (second, saved) = open()
                    capture.onMain {
                        check(saved.text.toString() == original)
                        IsolatedVisualDisplay.beforeLocalInput(host, second)
                        saved.setText(draft)
                    }
                    close(second, okay)
                    await("stored account name") { true.takeIf { account().profile.name == draft && account().name == draft } }
                    val (third, restored) = open()
                    capture.onMain {
                        check(restored.text.toString() == draft)
                        IsolatedVisualDisplay.beforeLocalInput(host, third)
                        restored.setText(original)
                    }
                    close(third, okay)
                    await("restored account name") { true.takeIf { account().profile.name == original && account().name == original } }
                } else if (id == "account-avatar-dialogs") {
                    val original = account().profile
                    val decor = host.window.decorView
                    val previewLabel = resourceLabel("account_settings_avatar_preview")
                    val color = resourceLabel("account_settings_notification_light_account_color")
                    val edit = resourceLabel("account_settings_avatar")
                    val icon = resourceLabel("account_settings_avatar_mode_icon")
                    val image = resourceLabel("account_settings_avatar_mode_image")
                    fun control(window: View, name: String) = await("control $name") {
                        capture.onMain { label(window, name)?.takeIf { it.getLocalVisibleRect(Rect()) } }
                    }
                    val preview = control(decor, previewLabel)
                    val colorAction = control(decor, color)
                    val editAction = control(decor, edit)
                    val monogram = resourceLabel("account_settings_avatar_mode_monogram")
                    val type = resourceLabel("account_settings_avatar_type")
                    val compact = args.getString("visualDisplayWidthPx") == "448"
                    val mode = control(decor, if (compact) type else icon)
                    fun chooseMode(name: String, captureOptions: Boolean = false) {
                        val trigger = control(decor, type)
                        capture.onMain { tap(host, decor, trigger) }
                        val pane = await("avatar type popup") { capture.onMain {
                            (decor as ViewGroup).descendants.filterIsInstance<ViewGroup>().singleOrNull {
                                it.isShown && it.accessibilityPaneTitle?.toString() == type && it.isLaidOut
                            }
                        } }
                        fun option(name: String) = await("selectable avatar type $name") { capture.onMain {
                            pane.descendants.filterIsInstance<NativeDropdown<*>>().singleOrNull {
                                it.isShown && it.isEnabled && it.isFocusable &&
                                    it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES &&
                                    it.createAccessibilityNodeInfo()?.contentDescription?.toString() == name &&
                                    it.getLocalVisibleRect(Rect())
                            }
                        } }
                        val current = option(monogram)
                        check(capture.onMain { current.isSelected })
                        val choices = listOf(current, option(icon), option(image))
                        if (captureOptions) captureSettled("account-avatar-type-options")
                        capture.onMain { tap(host, decor, choices[listOf(monogram, icon, image).indexOf(name)]) }
                        await("avatar type popup retired") { capture.onMain { true.takeIf { !pane.isAttachedToWindow } } }
                    }
                    capture.onMain {
                        val avatar = visibleBounds(preview)
                        check(kotlin.math.abs(avatar.exactCenterX() - decor.width / 2f) <= 2 * context.resources.displayMetrics.density)
                        check(visibleBounds(colorAction).centerX() < avatar.left && visibleBounds(editAction).centerX() > avatar.right)
                        check(visibleBounds(mode).top >= avatar.bottom)
                    }
                    if (compact) {
                        chooseMode(monogram, captureOptions = true)
                        check(capture.onMain { decor.hasWindowFocus() && label(decor, monogram) != null })
                    } else {
                        val modes = listOf(control(decor, monogram), mode, control(decor, image))
                        capture.onMain {
                            check(label(decor, type) == null)
                            check(modes.map { visibleBounds(it).centerY() }.distinct().size == 1)
                        }
                    }
                    captureSettled("account-avatar-header")
                    for ((name, action) in listOf("color" to color, "monogram" to edit, "icon" to icon, "image" to image)) {
                        if (compact && action in listOf(icon, image)) {
                            chooseMode(action)
                        } else {
                            val target = control(decor, action)
                            capture.onMain { tap(host, decor, target) }
                        }
                        val sheet = popup(host, capture)
                        control(sheet, previewLabel)
                        if (name == "monogram") {
                            capture.onMain {
                                val editor = (sheet as ViewGroup).descendants.filterIsInstance<EditText>().single { it.isShown }
                                check(editor.text.toString() == original.avatar.avatarMonogram)
                                editor.setText("QA")
                            }
                        }
                        val cancel = control(sheet, resourceLabel("account_settings_cancel_action"))
                        capture.captureViewWindow(host, sheet, "account-avatar-$name-sheet")
                        capture.onMain { tap(host, sheet, cancel) }
                        await("avatar dialog closed") { capture.onMain { true.takeIf { decor.hasWindowFocus() && !sheet.isAttachedToWindow } } }
                        check(account().profile == original) { "Cancelling an avatar draft changed the saved profile." }
                        if (compact) control(decor, monogram)
                    }
                } else if (id == "account-avatar-editor") {
                    val color = resourceLabel("account_settings_general_color_title")
                    val monogram = resourceLabel("account_settings_general_avatar_monogram_title")
                    await("avatar editor bound to the synthetic monogram") {
                        capture.onMain { label(host, monogram)?.takeIf { label(host, color) != null } }
                    }
                } else {
                    val title = resourceLabel("account_settings_default_quoted_text_shown_label")
                    val style = resourceLabel("account_settings_quote_style_label")
                    val original = account().isDefaultQuotedTextShown
                    fun toggle(expected: Boolean) {
                        val control = await("quote toggle") {
                            capture.onMain {
                                var view: View? = label(host, title)
                                while (view != null && view !is NativeToggleRow) view = view.parent as? View
                                view?.takeIf { it.isLaidOut }
                            }
                        }
                        capture.onMain {
                            control.requestRectangleOnScreen(Rect(0, 0, control.width, control.height), true)
                            IsolatedVisualDisplay.beforeLocalInput(host, host.window.decorView)
                            check(control.getLocalVisibleRect(Rect()))
                            check(control.performClick())
                        }
                        await("saved quote setting and dependent style") {
                            val saved = account().isDefaultQuotedTextShown
                            capture.onMain { true.takeIf { saved == expected && (label(host, style) != null) == expected } }
                        }
                    }
                    try {
                        toggle(!original)
                    } finally {
                        if (account().isDefaultQuotedTextShown != original) toggle(original)
                    }
                }
                captureSettled(id)
            }
        } finally {
            assertNoActivity()
            session.close()
        }
    }

    private fun reveal(fragment: AccountSettingsFragment, key: String, capture: WindowCapture): View {
        val position = capture.onMain {
            val list = fragment.listView
            val index = (list.adapter as PreferencePositionCallback).getPreferenceAdapterPosition(key)
            check(index >= 0)
            (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(index, 0)
            index
        }
        return await("bound account setting $key") {
            capture.onMain { fragment.listView.findViewHolderForAdapterPosition(position)?.itemView
                ?.takeIf { it.isShown && it.getLocalVisibleRect(Rect()) } }
        }
    }

    private fun resourceLabel(name: String): String {
        val resource = context.resources.getIdentifier(name, "string", context.packageName)
        check(resource != 0)
        return context.getString(resource)
    }

    private fun popup(host: Activity, capture: WindowCapture) = await("owned settings dialog") {
        capture.onMain {
            IsolatedVisualDisplay.checkActivity(host)
            WindowInspector.getGlobalWindowViews().singleOrNull { view ->
                view !== host.window.decorView && view.display?.displayId == host.display?.displayId &&
                    view.context.packageName == context.packageName && view.isAttachedToWindow &&
                    view.hasWindowFocus() && view.isShown && view.isLaidOut
            }
        }
    }

    private fun visibleBounds(view: View) = Rect().also { check(view.getGlobalVisibleRect(it) && !it.isEmpty) }

    private fun tap(host: Activity, window: View, target: View) {
        IsolatedVisualDisplay.beforeLocalInput(host, window)
        check(target.rootView === window)
        val position = IntArray(2).also(target::getLocationInWindow)
        val origin = IntArray(2).also(window::getLocationInWindow)
        val bounds = Rect().also { check(target.getLocalVisibleRect(it)) }
        val x = position[0] - origin[0] + bounds.exactCenterX()
        val y = position[1] - origin[1] + bounds.exactCenterY()
        check(x >= 0 && x < window.width && y >= 0 && y < window.height)
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            try {
                event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                check(window.dispatchTouchEvent(event))
            } finally { event.recycle() }
        }
    }

    private fun label(host: Activity, wanted: String): View? = label(host.window.decorView, wanted)

    private fun label(root: View, wanted: String): View? {
        fun find(view: View): View? {
            if (!view.isShown) return null
            val text = when (view) {
                is ParagraphView -> view.getText()
                is TextView -> view.text
                else -> null
            }
            if (text?.toString() == wanted || view.contentDescription?.toString() == wanted) return view
            if (view is ViewGroup) for (index in 0 until view.childCount) {
                find(view.getChildAt(index))?.let { return it }
            }
            return null
        }
        return find(root)
    }

    private fun <T : Any> await(description: String, block: () -> T?): T {
        val deadline = SystemClock.uptimeMillis() + 10_000
        do {
            block()?.let { return it }
            SystemClock.sleep(35)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Timed out waiting for $description.")
    }
}
