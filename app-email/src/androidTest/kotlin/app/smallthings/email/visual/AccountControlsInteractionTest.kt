package app.smallthings.email.visual

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.preference.PreferenceGroup.PreferencePositionCallback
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
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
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
        check(id in setOf("account-root-notifications", "account-avatar-editor", "account-quote-controls"))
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
                    val last = reveal(main, "remove_account", capture)
                    capture.onMain {
                        val adapter = checkNotNull(main.listView.adapter)
                        check((adapter as PreferencePositionCallback).getPreferenceAdapterPosition("remove_account") == adapter.itemCount - 1)
                        check(last.isShown && last.getLocalVisibleRect(Rect()))
                    }
                    captureSettled("account-actions-bottom")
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

    private fun label(host: Activity, wanted: String): View? {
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
        return find(host.window.decorView)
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
