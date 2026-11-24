package app.smallthings.email.visual

import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.descendants
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsFragment
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.text.view.ParagraphView

@RunWith(AndroidJUnit4::class)
class ClientIdentityRouteTest {
    private val ins = InstrumentationRegistry.getInstrumentation()

    @Test fun openIdentityProfileAndDiscardDraft() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-client-identity")
        check(args.getString("visualFixture") == "client-identity-profile")
        check(args.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
        val context = ins.targetContext
        VisualFixtureAdapter.assertIsolatedPackage(context)
        val session = HomeOverviewVisualFixtures.seed(context)
        try {
            val manager = GlobalContext.get().get<LegacyAccountManager>()
            fun stored() = checkNotNull(manager.findById(session.accountId)).let { it.incomingServerSettings to it.outgoingServerSettings }
            val before = stored()
            IsolatedVisualDisplay.runIfRequested {
                val c = WindowCapture(ins, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                val owner = IsolatedVisualDisplay.startActivity(Intent(context, AccountSettingsActivity::class.java)
                    .putExtra("accountUuid", session.accountId.toString()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as AccountSettingsActivity
                val root = await("account controls", c) { owner.supportFragmentManager.fragments.filterIsInstance<AccountSettingsFragment>()
                    .singleOrNull { it.isVisible && it.preferenceScreen?.key == "main" && it.listView.isLaidOut && it.listView.childCount > 0 } }
                val index = c.onMain {
                    val position = (root.listView.adapter as PreferencePositionCallback).getPreferenceAdapterPosition("account_client_identity")
                    check(position >= 0)
                    (root.listView.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position, 0)
                    position
                }
                val row = await("Privacy client identity row", c) { root.listView.findViewHolderForAdapterPosition(index)?.itemView?.takeIf(::visible) }
                c.onMain { IsolatedVisualDisplay.beforeLocalInput(owner, owner.window.decorView); check(row.performClick()) }
                val host = await("actual identity destination", c) {
                    ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<FeatureLauncherActivity>()
                        .singleOrNull { it.window.decorView.hasWindowFocus() && it.taskId == owner.taskId }
                }
                c.onMain { IsolatedVisualDisplay.checkChild(owner, host, FeatureLauncherActivity::class.java.name) }
                val decor = host.window.decorView as ViewGroup
                fun string(key: String): String = context.getString(context.resources.getIdentifier(key, "string", context.packageName).also {
                    check(it != 0) { "Missing identity label " + key }
                })
                fun texts(v: View) = listOfNotNull((v as? ParagraphView)?.getText()?.toString(),
                    (v as? TextView)?.text?.toString(), v.contentDescription?.toString(), v.createAccessibilityNodeInfo()?.contentDescription?.toString())
                fun label(key: String) = decor.descendants.firstOrNull { visible(it) && string(key) in texts(it) }
                val profileLabel = string("account_server_settings_client_profile")
                val custom = string("account_server_settings_client_custom")
                val profile = await("dedicated identity title and profile", c) {
                    if (label("account_server_settings_client_identity_title") == null) return@await null
                    decor.descendants.filterIsInstance<NativeDropdown<*>>().singleOrNull { field -> visible(field) &&
                        field.descendants.any { profileLabel in texts(it) } }
                }
                c.onMain {
                    val prohibited = setOf("Server", "Server name", "Port", "Password", "Username")
                    check(decor.descendants.none { visible(it) && texts(it).any(prohibited::contains) })
                }
                val clientInfo = await("enabled client information switch", c) {
                    val wanted = string("account_server_settings_incoming_imap_send_client_info_label")
                    decor.descendants.filterIsInstance<NativeToggleRow>().singleOrNull { toggle -> visible(toggle) &&
                        toggle.isEnabled && toggle.descendants.any { wanted in texts(it) } }
                }
                val checked = c.onMain { checkNotNull(clientInfo.createAccessibilityNodeInfo()).isChecked }
                for (expected in listOf(!checked, checked)) {
                    c.onMain { IsolatedVisualDisplay.beforeLocalInput(host, decor)
                        check(clientInfo.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)) }
                    await("reflected transient switch state", c) { true.takeIf { clientInfo.createAccessibilityNodeInfo()?.isChecked == expected } }
                    check(stored() == before)
                }
                c.captureActivity(host, "client-identity-profile")
                c.onMain { IsolatedVisualDisplay.beforeLocalInput(host, decor); check(profile.performClick()) }
                val pane = await("client profile chooser", c) { decor.descendants.filterIsInstance<ViewGroup>()
                    .singleOrNull { visible(it) && it.accessibilityPaneTitle?.toString() == profileLabel } }
                val option = await("custom choice", c) {
                    val wheel = pane.descendants.filterIsInstance<ViewGroup>().single { it.createAccessibilityNodeInfo()?.className == "android.widget.NumberPicker" }
                    val match = wheel.descendants.filterIsInstance<NativeDropdown<*>>().singleOrNull { field ->
                        visible(field) && field.isEnabled && field.isFocusable && field.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES &&
                            texts(field).any { it.lineSequence().any { line -> line.trim() == custom } }
                    }
                    if (match != null) return@await match
                    if (wheel.createAccessibilityNodeInfo()?.actionList?.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD } == true) {
                        IsolatedVisualDisplay.beforeLocalInput(host, decor)
                        wheel.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
                    }
                    null
                }
                c.onMain { IsolatedVisualDisplay.beforeLocalInput(host, decor)
                    check(option.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)) }
                val expectedHints = setOf(string("account_server_settings_client_name"), string("account_server_settings_client_version"))
                await("custom name and version editors", c) {
                    val editorHints = decor.descendants.filterIsInstance<EditText>().filter(::visible)
                        .mapNotNull { it.createAccessibilityNodeInfo()?.hintText?.toString() }.toSet()
                    true.takeIf { !pane.isAttachedToWindow && editorHints.containsAll(expectedHints) }
                }
                c.captureActivity(host, "client-identity-custom")
                check(stored() == before)
                c.onMain { IsolatedVisualDisplay.beforeLocalInput(host, decor); host.onBackPressedDispatcher.onBackPressed() }
                await("account settings after Back", c) { true.takeIf { owner.window.decorView.hasWindowFocus() } }
                check(stored() == before)
                ins.sendStatus(0, Bundle().apply { putString("emailClientIdentity", "actual-privacy-route,profile-only,custom-draft,back-preserved-server-settings") })
            }
        } finally { session.close() }
    }
    private fun visible(v: View) = v.isShown && v.isAttachedToWindow && v.isLaidOut && v.getGlobalVisibleRect(Rect())
    private fun <T : Any> await(label: String, c: WindowCapture, body: () -> T?): T {
        val end = SystemClock.uptimeMillis() + 12_000
        while (SystemClock.uptimeMillis() < end) {
            c.onMain(body)?.let { return it }
            SystemClock.sleep(30)
        }
        error("Timed out waiting for " + label)
    }
}
