package app.smallthings.email.visual

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Process
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.compat.feature.widget.shortcut.LauncherShortcutActivity
import app.smallthings.email.compat.feature.widget.unread.UnreadWidgetChooseAccountActivity
import app.smallthings.email.compat.feature.widget.unread.UnreadWidgetConfigurationActivity
import app.smallthings.email.legacy.ui.choosefolder.ChooseFolderActivity
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeToggleRow
import app.smallthings.email.compat.feature.widget.unread.R as WidgetR
import app.smallthings.email.legacy.ui.R as LegacyR

/** Exercise configuration and chooser windows without committing a widget or a shortcut. */
@RunWith(AndroidJUnit4::class)
class WidgetShortcutRoutesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun capturePickerRoutes() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-widget-routes")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        val fixture = args.getString("visualFixture")
        check(fixture == "widget-configuration" || fixture == "shortcut-accounts")
        VisualFixtureAdapter.assertIsolatedPackage(context)
        val session = HomeOverviewVisualFixtures.seed(context)
        try {
            IsolatedVisualDisplay.runIfRequested {
                val capture = WindowCapture(instrumentation, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                if (fixture == "widget-configuration") exerciseWidget(capture) else exerciseShortcut(capture)
            }
        } finally {
            session.close()
        }
    }

    private fun exerciseWidget(capture: WindowCapture) {
        // The configuration fragment only persists an ID on Done. No launcher host or provider is needed to cancel.
        val host = IsolatedVisualDisplay.startActivity(Intent(context, UnreadWidgetConfigurationActivity::class.java)
            .setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 467293)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as UnreadWidgetConfigurationActivity
        val root = host.window.decorView as ViewGroup
        fun row(title: Int) = root.descendants.filterIsInstance<NativeSettingsRow>()
            .singleOrNull { it.titleView.text.toString() == context.getString(title) && visible(it) }
        await("widget account and inactive folder controls") {
            capture.onMain { root.hasWindowFocus() && row(WidgetR.string.unread_widget_account_title) != null &&
                row(WidgetR.string.unread_widget_folder_title)?.isEnabled == false }
        }
        capture.captureActivity(host, "widget-configuration")
        capture.onMain { click(host, checkNotNull(row(WidgetR.string.unread_widget_account_title))) }

        val accountHost = child(host, UnreadWidgetChooseAccountActivity::class.java, capture)
        val accountRow = awaitAccountRow(accountHost, capture)
        capture.captureActivity(accountHost, "widget-accounts")
        capture.onMain {
            val list = accountHost.findViewById<ListView>(android.R.id.list)
            val position = list.getPositionForView(accountRow)
            check(position >= 0)
            IsolatedVisualDisplay.beforeLocalInput(accountHost, accountHost.window.decorView)
            check(list.performItemClick(accountRow, position, list.getItemIdAtPosition(position)))
        }

        await("selected account returned and toggle enabled") {
            capture.onMain { root.hasWindowFocus() && row(WidgetR.string.unread_widget_account_title)?.detailView?.text?.toString() == "Visual Mail" &&
                root.descendants.filterIsInstance<NativeToggleRow>().singleOrNull()?.isEnabled == true }
        }
        capture.onMain { click(host, root.descendants.filterIsInstance<NativeToggleRow>().single()) }
        await("widget folder choice enabled") {
            capture.onMain { row(WidgetR.string.unread_widget_folder_title)?.isEnabled == true }
        }
        capture.captureActivity(host, "widget-folder-enabled")
        capture.onMain { click(host, checkNotNull(row(WidgetR.string.unread_widget_folder_title))) }
        val folderHost = child(host, ChooseFolderActivity::class.java, capture)
        await("widget folder picker populated") {
            capture.onMain { (folderHost.window.decorView as ViewGroup).descendants.any {
                it.id == LegacyR.id.folder_name && visible(it)
            } }
        }
        capture.captureActivity(folderHost, "widget-folder-picker")
        back(folderHost, capture)
        await("returned to widget draft") { capture.onMain { root.hasWindowFocus() && !host.isFinishing } }
        back(host, capture)
    }

    private fun exerciseShortcut(capture: WindowCapture) {
        val component = ComponentName(context, LauncherShortcutActivity::class.java)
        val pm = context.packageManager
        val initial = pm.getComponentEnabledSetting(component)
        check(pm.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS).applicationInfo.uid == Process.myUid())
        try {
            // Seeding the app-owned Demo account bypasses the component enablement normally done during setup.
            pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            val host = IsolatedVisualDisplay.startActivity(Intent(Intent.ACTION_CREATE_SHORTCUT)
                .setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as LauncherShortcutActivity
            awaitAccountRow(host, capture)
            capture.captureActivity(host, "shortcut-accounts")
            back(host, capture)
        } finally {
            pm.setComponentEnabledSetting(component, initial, PackageManager.DONT_KILL_APP)
        }
    }

    private fun awaitAccountRow(host: Activity, capture: WindowCapture): View {
        var result: View? = null
        await("bound synthetic account and email") {
            capture.onMain {
                val list = host.findViewById<ListView>(android.R.id.list)
                result = (0 until list.childCount).map(list::getChildAt).firstOrNull { row ->
                    visible(row) && row.findViewById<TextView>(LegacyR.id.description)?.text?.toString() == "Visual Mail" &&
                        row.findViewById<TextView>(LegacyR.id.email)?.text?.toString() == "preview@example.invalid"
                }
                host.window.decorView.hasWindowFocus() && result != null
            }
        }
        return checkNotNull(result)
    }

    private fun <T : Activity> child(parent: Activity, type: Class<T>, capture: WindowCapture): T {
        var result: T? = null
        await("owned child ${type.simpleName}") {
            capture.onMain {
                val host = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filter { type.isInstance(it) && it.window.decorView.hasWindowFocus() }.singleOrNull()
                if (host != null) {
                    IsolatedVisualDisplay.checkChild(parent, host, type.name)
                    result = type.cast(host)
                }
                result != null
            }
        }
        return checkNotNull(result)
    }

    private fun back(host: ComponentActivity, capture: WindowCapture) {
        capture.onMain {
            IsolatedVisualDisplay.beforeLocalInput(host, host.window.decorView)
            host.onBackPressedDispatcher.onBackPressed()
        }
    }

    private fun click(host: Activity, view: View) {
        IsolatedVisualDisplay.beforeLocalInput(host, host.window.decorView)
        check(view.rootView === host.window.decorView && visible(view) && view.isEnabled && view.performClick())
    }

    private fun visible(view: View) = view.isShown && view.width > 0 && view.height > 0 && view.getGlobalVisibleRect(Rect())

    private fun await(description: String, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (!predicate()) {
            check(SystemClock.uptimeMillis() < deadline) { "Timed out waiting for $description" }
            SystemClock.sleep(40)
        }
    }
}
