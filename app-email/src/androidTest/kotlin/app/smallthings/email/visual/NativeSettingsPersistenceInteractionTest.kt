package app.smallthings.email.visual

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.view.View
import android.view.ViewGroup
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
            tapPreference(host, row, key)
            choose(host, none)
            until("persisted empty auto-select folder") { manager.findById(first.accountId)?.let { it.autoExpandFolderId == null } == true }
        }
        withActivity(accountSettings("folders")) { host ->
            val row = preference(host, key)
            until("reopened empty folder selection") { capture.onMain {
                row.findPreference<ListPreference>(key)?.let { it.isEnabled && it.summary.toString() == none } == true
            } }
            tapPreference(host, row, key)
            choose(host, "Inbox")
            until("persisted Inbox selection") { manager.findById(first.accountId)?.autoExpandFolderId == original }
        }
        check(requireNotNull(manager.findById(second)).autoExpandFolderId == neighbor)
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

    private fun MailBehaviorFixture.choose(host: Activity, option: String) {
        val root = host.window.decorView as ViewGroup
        tap(host, root) {
            val pane = root.descendants.filterIsInstance<ViewGroup>().singleOrNull { visible(it) && it.accessibilityPaneTitle != null &&
                it.descendants.any { child -> child is NativeDropdown<*> && child.isFocusable } }
            pane?.descendants?.filterIsInstance<NativeDropdown<*>>()?.singleOrNull {
                visible(it) && it.isFocusable && it.createAccessibilityNodeInfo()?.contentDescription?.toString() == option
            }
        }
    }
}
