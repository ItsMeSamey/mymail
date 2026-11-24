package app.smallthings.email.visual

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.legacy.activity.ChooseIdentity
import app.smallthings.email.legacy.activity.EditIdentity
import app.smallthings.email.legacy.activity.ManageIdentities
import app.smallthings.email.legacy.activity.setup.AccountSetupComposition
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.choosefolder.ChooseFolderActivity
import app.smallthings.email.legacy.ui.messagesource.MessageSourceActivity
import app.smallthings.email.legacy.ui.push.PushInfoActivity
import app.smallthings.email.legacy.ui.settings.SettingsActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsActivity
import app.smallthings.email.legacy.ui.settings.notificationactions.NotificationActionsSettingsActivity
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import smallthingz.ui.text.view.ParagraphView

/** Actual settings destinations with one offline Demo account, including the backup host's required account. */
@RunWith(AndroidJUnit4::class)
class RouteAuditCaptureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun captureSettingsRoute() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-routes")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        val id = checkNotNull(args.getString("visualFixture"))
        VisualFixtureAdapter.assertIsolatedPackage(context)
        val session = HomeOverviewVisualFixtures.seed(context)
        try {
            IsolatedVisualDisplay.runIfRequested {
                val account = session.accountId
                fun launch(target: FeatureLauncherTarget) = FeatureLauncherActivity.getIntent(context, target)
                fun legacy(screen: String) = Intent(context, AccountSettingsActivity::class.java)
                    .putExtra("accountUuid", account.toString()).putExtra("startScreen", screen)
                val reference = MessageReference(account, session.inboxFolderId, "07-localpart-exceeds-length-limit")
                val (intent, title) = when (id) {
                    "route-headers" -> Intent(context, MessageSourceActivity::class.java)
                        .putExtra("reference", reference.toIdentityString()) to "show_headers_action"
                    "route-push-info" -> Intent(context, PushInfoActivity::class.java) to "push_info_title"
                    "route-move", "route-copy" -> {
                        val action = if (id == "route-move") ChooseFolderActivity.Action.MOVE else ChooseFolderActivity.Action.COPY
                        ChooseFolderActivity.buildLaunchIntent(context, action, account, session.inboxFolderId, messageReference = reference) to
                            (if (id == "route-move") "choose_folder_move_title" else "choose_folder_copy_title")
                    }
                    "route-incoming" -> launch(FeatureLauncherTarget.AccountEditIncomingSettings(account)) to "account_server_settings_incoming_top_bar_title"
                    "route-outgoing" -> launch(FeatureLauncherTarget.AccountEditOutgoingSettings(account)) to "account_server_settings_outgoing_top_bar_title"
                    "route-reading" -> launch(FeatureLauncherTarget.AccountReadingMailSettings(account)) to "account_settings_reading_mail"
                    "route-sync" -> launch(FeatureLauncherTarget.AccountSyncAndNotifications(account)) to "account_settings_notificaction_and_sync"
                    "route-fetching" -> launch(FeatureLauncherTarget.AccountFetchingMailSettings(account)) to "account_settings_fetching_mail"
                    "route-advanced" -> launch(FeatureLauncherTarget.AccountAdvancedFetchingMailSettings(account)) to "account_settings_push_advanced_title"
                    "route-sending" -> launch(FeatureLauncherTarget.AccountSendingMailSettings(account)) to "account_settings_composition"
                    "route-search" -> launch(FeatureLauncherTarget.AccountSearchSettings(account)) to "account_settings_search_action"
                    "route-special-folders" -> legacy("folders") to "account_settings_special_folders"
                    "route-openpgp" -> legacy("openpgp") to "account_settings_crypto"
                    "route-fonts" -> GeneralSettingsActivity.getIntent(context, "font_size") to "font_size_settings_title"
                    "route-notification-actions" -> Intent(context, NotificationActionsSettingsActivity::class.java) to "notification_actions_settings_title"
                    "route-identities" -> Intent(context, ManageIdentities::class.java)
                        .putExtra(ChooseIdentity.EXTRA_ACCOUNT, account.toString()) to "manage_identities_title"
                    "route-identity-edit" -> Intent(context, EditIdentity::class.java)
                        .putExtra(EditIdentity.EXTRA_ACCOUNT, account.toString()) to "new_identity_action"
                    "route-composition" -> Intent(context, AccountSetupComposition::class.java)
                        .putExtra("account", account.toString()) to null
                    "route-import", "route-import-results", "route-export" -> Intent(context, SettingsActivity::class.java) to null
                    "route-debug-notifications" -> launch(FeatureLauncherTarget.SecretDebugSettingsNotification) to null
                    "route-debug-flags" -> launch(FeatureLauncherTarget.SecretDebugSettingsFeatureFlag) to null
                    else -> error("Unknown account route $id")
                }
                val host = IsolatedVisualDisplay.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                val capture = WindowCapture(instrumentation, { listOf(account.toString()) }, session::assertOwnedAccountsOnly)
                val decor = host.window.decorView as ViewGroup
                await("real route and body") {
                    capture.onMain {
                        decor.hasWindowFocus() && labels(decor).size >= 2 &&
                            (title == null || labels(decor).any { it.first == text(title) })
                    }
                }
                var importGuard: AutoCloseable? = null
                try {
                    if (id in setOf("route-import", "route-import-results", "route-export")) {
                        val isExport = id == "route-export"
                        val row = text(if (isExport) "settings_export_title" else "settings_import_title")
                        val target = awaitView("settings backup row", capture) {
                            labels(decor).firstOrNull { it.first == row }?.second ?: run {
                                val list = host.findViewById<RecyclerView>(R.id.settings_list)
                                if (list != null && list.canScrollVertically(1)) list.scrollBy(0, list.height / 2)
                                null
                            }
                        }
                        capture.onMain {
                            target.requestRectangleOnScreen(Rect(0, 0, target.width, target.height), true)
                            click(host, decor, target)
                        }
                        val fragmentType = if (isExport) "SettingsExportFragment" else "SettingsImportFragment"
                        await("actual backup fragment") {
                            capture.onMain { fragments(host as FragmentActivity).any { it.isVisible && it.javaClass.simpleName == fragmentType } }
                        }
                        if (id == "route-import-results") {
                            importGuard = capture.onMain { ImportResultsFixture.bind(host) }
                            await("fixed synthetic import result model") { capture.onMain { ImportResultsFixture.isApplied(host) } }
                        }
                    }
                    if (id == "route-headers") {
                        await("rendered offline headers") {
                            capture.onMain {
                                host.findViewById<NativeXmlTextView>(R.id.message_source)?.text?.contains("Subject:", ignoreCase = true) == true
                            }
                        }
                    }
                    if (title != null) {
                        val width = capture.onMain { labels(decor).filter { it.first == text(title) }.maxOf { it.second.width } }
                        instrumentation.sendStatus(0, Bundle().apply { putInt("routeVisibleTitleWidthPx", width) })
                    }
                    capture.onMain { decor.descendants.filterIsInstance<EditText>().forEach { it.isCursorVisible = false } }
                    capture.captureActivity(host, id)
                    val scrolled = capture.onMain {
                        val scroll = decor.descendants.filter { visible(it) && it.canScrollVertically(1) }
                            .firstOrNull { it is RecyclerView || it is ScrollView }
                        when (scroll) {
                            is RecyclerView -> { scroll.scrollBy(0, scroll.height * 4); true }
                            is ScrollView -> { scroll.scrollTo(0, scroll.getChildAt(0)?.height ?: 0); true }
                            else -> false
                        }
                    }
                    if (scrolled) {
                        SystemClock.sleep(650)
                        capture.captureActivity(host, "$id-bottom")
                    }
                } finally {
                    capture.onMain { importGuard?.close() }
                }
            }
        } finally { session.close() }
    }

    private fun text(name: String) = context.getString(context.resources.getIdentifier(name, "string", context.packageName).also { check(it != 0) })

    private fun fragments(host: FragmentActivity): List<Fragment> {
        fun nested(f: Fragment): List<Fragment> = listOf(f) + f.childFragmentManager.fragments.filter { it.isAdded }.flatMap(::nested)
        return host.supportFragmentManager.fragments.filter { it.isAdded }.flatMap(::nested)
    }

    private fun labels(root: ViewGroup): List<Pair<String, View>> = root.descendants.filter(::visible).mapNotNull { v ->
        val value = when (v) {
            is TextView -> v.text
            is ParagraphView -> v.getText()
            else -> v.contentDescription
        }?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        value to v
    }.toList()

    private fun click(host: Activity, decor: View, target: View) {
        IsolatedVisualDisplay.beforeLocalInput(host, decor)
        val action = generateSequence(target) { it.parent as? View }.first { it.isClickable && it.isEnabled }
        check(action.rootView === decor && visible(action) && action.performClick())
    }

    private fun visible(v: View) = v.isShown && v.width > 0 && v.height > 0 && v.getGlobalVisibleRect(Rect())

    private fun awaitView(description: String, capture: WindowCapture, find: () -> View?): View {
        var value: View? = null
        await(description) { capture.onMain { value = find(); value != null } }
        return checkNotNull(value)
    }

    private fun await(description: String, predicate: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 10_000
        while (!predicate()) {
            check(SystemClock.uptimeMillis() < end) { "Timed out waiting for $description." }
            SystemClock.sleep(32)
        }
    }
}
