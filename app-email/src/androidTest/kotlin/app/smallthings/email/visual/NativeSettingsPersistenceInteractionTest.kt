package app.smallthings.email.visual

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.descendants
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.preference.ListPreference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.preference.TwoStatePreference
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.ui.managefolders.ManageFoldersActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.components.NativeToggleRow

@RunWith(AndroidJUnit4::class)
class NativeSettingsPersistenceInteractionTest {
    @Test fun specialFolderSelectionSurvivesReopen() = MailBehaviorFixture.run("settings-special-folder-persistence") {
        val key = "auto_select_folder"
        val original = requireNotNull(manager.findById(first.accountId)).autoExpandFolderId
        check(original == first.inboxFolderId)
        val neighbor = requireNotNull(manager.findById(second)).autoExpandFolderId
        val none = string("account_settings_no_folder_selected")
        withActivity(accountSettings("folders")) { host ->
            val row = preference(host, key)
            until("loaded Inbox selection") { capture.onMain {
                row.findPreference<ListPreference>(key)?.let { it.isEnabled && it.entryValues.size > 1 &&
                    it.value == "MANUAL|" + first.inboxFolderId } == true
            } }
            chooseFolder(host, row, key, none)
            until("persisted empty auto-select folder") { manager.findById(first.accountId)?.let { it.autoExpandFolderId == null } == true }
        }
        withActivity(accountSettings("folders")) { host ->
            val row = preference(host, key)
            until("reopened empty folder selection") { capture.onMain {
                row.findPreference<ListPreference>(key)?.let { it.isEnabled && it.summary.toString() == none } == true
            } }
            chooseFolder(host, row, key, "Inbox")
            until("persisted Inbox selection") { manager.findById(first.accountId)?.autoExpandFolderId == original }
        }
        check(requireNotNull(manager.findById(second)).autoExpandFolderId == neighbor)
    }

    @Test fun pendingImportedFolderSurvivesBackAndExplicitNoneClearsIt() =
        MailBehaviorFixture.run("settings-pending-imported-folder") {
            val key = "auto_select_folder"
            val importedFolder = "Pending imported folder"
            manager.updateSync(first.accountId) {
                it.copy(autoExpandFolderId = null, importedAutoExpandFolder = importedFolder)
            }

            withActivity(accountSettings("folders")) { host ->
                val fragment = preference(host, key)
                val pending = string("imported_auto_select_folder_pending")
                val none = string("account_settings_no_folder_selected")
                until("pending import shown separately from None") { capture.onMain {
                    fragment.findPreference<ListPreference>(key)?.let { preference ->
                        preference.isEnabled && preference.summary.toString() == pending &&
                            preference.entries.count { it.toString() == none } == 1
                    } == true
                } }

                chooseFolder(host, fragment, key, option = null)
                check(manager.findById(first.accountId)?.importedAutoExpandFolder == importedFolder)
                chooseFolder(host, fragment, key, none)
                until("explicit None cleared the imported folder") {
                    manager.findById(first.accountId)?.let {
                        it.autoExpandFolderId == null && it.importedAutoExpandFolder == null
                    } == true
                }
            }
        }

    @Test fun folderPropertySurvivesReopen() = MailBehaviorFixture.run("settings-folder-property-persistence") {
        val store = GlobalContext.get().get<LocalStoreProvider>().getInstance(first.accountId)
        fun topGroup(): Boolean = store.getFolder(first.inboxFolderId).also { it.open() }.isInTopGroup
        val before = topGroup()
        val intent = Intent(context, ManageFoldersActivity::class.java).putExtra("account", first.accountId.toString())
        for (change in listOf(true, false)) withActivity(intent) { host ->
            click(host, host.window.decorView, "Inbox")
            val key = "folder_settings_in_top_group"
            val fragment = preference(host, key)
            check(capture.onMain { requireNotNull(fragment.findPreference<TwoStatePreference>(key)).isChecked } ==
                if (change) before else !before)
            if (change) {
                tapPreference(host, fragment, key)
                until("authoritative Inbox top-group write") { topGroup() != before }
            }
        }
    }

    @Test fun privacySelectionSurvivesReopen() = MailBehaviorFixture.run("settings-privacy-persistence") {
        val key = "account_hide_timezone"
        val before = requireNotNull(manager.findById(first.accountId)).isHideTimeZone
        val neighbor = requireNotNull(manager.findById(second)).isHideTimeZone
        for (change in listOf(true, false)) withActivity(accountSettings("main")) { host ->
            val fragment = preference(host, key)
            check(capture.onMain { requireNotNull(fragment.findPreference<TwoStatePreference>(key)).isChecked } ==
                if (change) before else !before)
            if (change) {
                tapPreference(host, fragment, key)
                until("saved mailbox time zone privacy") { manager.findById(first.accountId)?.isHideTimeZone == !before }
            }
        }
        check(requireNotNull(manager.findById(second)).isHideTimeZone == neighbor)
    }

    @Test fun sendingChoiceChangesNewComposer() = MailBehaviorFixture.run("settings-sending-persistence") {
        val before = requireNotNull(manager.findById(first.accountId)).isAlwaysShowCcBcc
        val neighbor = requireNotNull(manager.findById(second)).isAlwaysShowCcBcc
        val title = string("account_settings_always_show_cc_bcc_label")
        val intent = FeatureLauncherActivity.getIntent(context, FeatureLauncherTarget.AccountSendingMailSettings(first.accountId))
        for (change in listOf(true, false)) withActivity(intent) { host ->
            val root = host.window.decorView as ViewGroup
            fun toggle() = root.descendants.filterIsInstance<NativeToggleRow>().singleOrNull { visible(it) && label(it, title) != null }
            until("rebound Sending choice") { capture.onMain {
                toggle()?.createAccessibilityNodeInfo()?.isChecked == if (change) before else !before
            } }
            if (change) {
                tap(host, root) { toggle() }
                until("saved account Cc/Bcc setting") { manager.findById(first.accountId)?.isAlwaysShowCcBcc == !before }
            }
        }
        val component = ComponentName(context, MessageCompose::class.java)
        val pm = context.packageManager
        val previous = pm.getComponentEnabledSetting(component)
        try {
            val info = pm.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
            check(!info.exported && info.applicationInfo.uid == android.os.Process.myUid())
            pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            withActivity(Intent(context, MessageCompose::class.java).setAction(MessageCompose.ACTION_COMPOSE)
                .putExtra(MessageCompose.EXTRA_ACCOUNT, first.accountId.toString())) { host ->
                until("new compose recipient rows reflect Sending setting") { capture.onMain {
                    host.findViewById<View>(res("to"))?.isShown == true &&
                        listOf("cc_wrapper", "bcc_wrapper").all { host.findViewById<View>(res(it))?.isShown == !before }
                } }
            }
        } finally {
            pm.setComponentEnabledSetting(component, previous, PackageManager.DONT_KILL_APP)
        }
        check(requireNotNull(manager.findById(second)).isAlwaysShowCcBcc == neighbor)
    }

    private fun MailBehaviorFixture.accountSettings(screen: String) = Intent(context, AccountSettingsActivity::class.java)
        .putExtra("accountUuid", first.accountId.toString()).putExtra("startScreen", screen)

    private fun MailBehaviorFixture.withActivity(intent: Intent, action: (Activity) -> Unit) {
        val host = launch(intent)
        try { action(host) } finally { finish(host) }
    }

    private fun MailBehaviorFixture.preference(host: Activity, key: String): PreferenceFragmentCompat {
        fun fragments(manager: FragmentManager): Sequence<Fragment> = manager.fragments.asSequence().filter { it.isAdded }
            .flatMap { sequenceOf(it) + fragments(it.childFragmentManager) }
        var fragment: PreferenceFragmentCompat? = null
        until("bound preference " + key) {
            fragment = capture.onMain {
                fragments((host as FragmentActivity).supportFragmentManager).filterIsInstance<PreferenceFragmentCompat>()
                    .singleOrNull { it.isVisible && it.preferenceScreen?.findPreference<androidx.preference.Preference>(key) != null &&
                        it.listView.isLaidOut && it.listView.childCount > 0 }
            }
            fragment != null
        }
        return requireNotNull(fragment)
    }

    private fun MailBehaviorFixture.tapPreference(host: Activity, fragment: PreferenceFragmentCompat, key: String) {
        val position = capture.onMain {
            val index = (fragment.listView.adapter as PreferencePositionCallback).getPreferenceAdapterPosition(key)
            check(index >= 0)
            (fragment.listView.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(index, 0)
            index
        }
        tap(host, host.window.decorView) { fragment.listView.findViewHolderForAdapterPosition(position)?.itemView }
    }

    private fun MailBehaviorFixture.chooseFolder(
        host: Activity,
        fragment: PreferenceFragmentCompat,
        key: String,
        option: String?,
    ) {
        val root = host.window.decorView as ViewGroup
        val (title, count) = capture.onMain {
            val pref = requireNotNull(fragment.findPreference<ListPreference>(key))
            if (option != null) check(pref.entries.count { it.toString() == option } == 1)
            pref.title.toString() to pref.entries.size
        }
        val position = capture.onMain {
            val index = (fragment.listView.adapter as PreferencePositionCallback).getPreferenceAdapterPosition(key)
            check(index >= 0)
            (fragment.listView.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(index, 0)
            index
        }
        fun center(view: View): Int = IntArray(2).also(view::getLocationOnScreen)[1] + view.height / 2
        var anchorY = 0
        tap(host, root) {
            val holder = fragment.listView.findViewHolderForAdapterPosition(position)?.itemView as? ViewGroup
            holder?.descendants?.filterIsInstance<NativeDropdown<*>>()?.singleOrNull { visible(it) }?.also { anchorY = center(it) }
        }
        var wheel: ViewGroup? = null
        until("attached $title folder picker") {
            wheel = capture.onMain {
                root.descendants.filterIsInstance<ViewGroup>().singleOrNull { visible(it) && it.accessibilityPaneTitle == title }
                    ?.descendants?.filterIsInstance<ViewGroup>()?.singleOrNull {
                        visible(it) && it.createAccessibilityNodeInfo().className == "android.widget.NumberPicker"
                    }
            }
            wheel != null
        }
        val picker = requireNotNull(wheel)
        fun rows() = picker.descendants.filterIsInstance<NativeDropdown<*>>().filter {
            visible(it) && it.isFocusable && it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        fun name(row: View) = row.createAccessibilityNodeInfo().contentDescription?.toString()
        fun centered() = rows().singleOrNull { kotlin.math.abs(center(it) - anchorY) <= 1 }?.let(::name)
        until("fully presented current folder") { capture.onMain { centered() != null } }
        if (option == null) {
            capture.onMain {
                IsolatedVisualDisplay.beforeLocalInput(host, root)
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    check(root.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK)))
                }
            }
            until("folder picker closed") { capture.onMain { !picker.isAttachedToWindow } }
            return
        }

        // The wheel may wrap its option order to fit the space above and below this anchor.
        // Walk to its first edge and then forward. Each advertised step must expose a new centered row.
        var direction = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        repeat(count * 2) {
            val chosen = capture.onMain { rows().singleOrNull { name(it) == option } }
            if (chosen != null) {
                tap(host, root) { chosen.takeIf { it.isAttachedToWindow && it.isFocusable && name(it) == option } }
                return
            }
            guard()
            val previous = capture.onMain {
                check(picker.rootView === root && picker.windowToken === root.windowToken)
                val current = requireNotNull(centered())
                val actions = picker.createAccessibilityNodeInfo().actionList.map { it.id }
                if (direction !in actions) direction = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                check(direction in actions) { "Reached the folder picker edge without finding $option" }
                IsolatedVisualDisplay.beforeLocalInput(host, root)
                check(picker.performAccessibilityAction(direction, null))
                current
            }
            until("folder picker advanced from $previous") { capture.onMain { centered()?.let { it != previous } == true } }
        }
        error("Folder picker did not expose $option among $count entries")
    }
}
