package app.smallthings.email.visual

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.legacy.fragment.ConfirmationDialogFragment
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.managefolders.FolderSettingsFragment
import app.smallthings.email.legacy.ui.managefolders.ManageFoldersActivity
import app.smallthings.email.legacy.ui.settings.SettingsActivity
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import smallthingz.ui.text.view.ParagraphView

/** Real production screens, opened only in the synthetic offline visual application. */
@RunWith(AndroidJUnit4::class)
class SettingsScreenCaptureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun exerciseSettingsScreens() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixtureScope") == "isolated-demo-settings-screens")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        val id = checkNotNull(args.getString("visualFixture"))
        check(id in setOf("settings-agent", "settings-agent-baseline", "manage-folders", "manage-folder-actions"))
        VisualFixtureAdapter.assertIsolatedPackage(context)
        assertNoActivities()
        val session = HomeOverviewVisualFixtures.seed(context)
        try {
            IsolatedVisualDisplay.runIfRequested {
                val capture = WindowCapture(instrumentation, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                if (id == "manage-folders" || id == "manage-folder-actions") {
                    val intent = Intent(context, ManageFoldersActivity::class.java).putExtra("account", session.accountId.toString())
                    val host = IsolatedVisualDisplay.startActivity(intent)
                    val list = await("populated folder list") {
                        capture.onMain { host.findViewById<RecyclerView>(R.id.folderList)?.takeIf { it.childCount > 0 && it.hasWindowFocus() } }
                    }
                    val inbox = await("synthetic inbox") { capture.onMain { label(list, "Inbox")?.takeIf(::visible) } }
                    capture.captureActivity(host, id)
                    capture.onMain { tap(host, host.window.decorView, inbox) }
                    await("folder settings") { capture.onMain { label(host.window.decorView, host.getString(R.string.folder_settings_in_top_group_label))?.takeIf(::visible) } }
                    capture.captureActivity(host, "manage-folder-detail")
                    if (id == "manage-folder-actions") {
                        checkFolderActions(host as ManageFoldersActivity, capture)
                        val storedIds = GlobalContext.get().get<BackendStorageFactory>().createBackendStorage(session.accountId)
                            .getFolder("inbox").getMessageServerIds()
                        check(storedIds == HomeOverviewVisualFixtures.expectedInboxMessageIds)
                    }
                } else {
                    val host = IsolatedVisualDisplay.startActivity(Intent(context, SettingsActivity::class.java))
                    val title = string("mcp_agent_access")
                    val agent = await("Agent access settings row") { capture.onMain { label(host.window.decorView, title)?.takeIf(::visible) } }
                    capture.onMain { tap(host, host.window.decorView, agent) }
                    val component = "app.smallthings.email.feature.mcp.ui.McpSettingsActivity"
                    val child = await("agent settings activity") {
                        capture.onMain { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                            .singleOrNull { it.javaClass.name == component && it.taskId == host.taskId }?.also {
                                IsolatedVisualDisplay.checkChild(host, it, component)
                            } }
                    }
                    val state = await("agent settings home") {
                        capture.onMain {
                            listOf("mcp_no_connections", "mcp_unavailable").firstOrNull { key ->
                                label(child.window.decorView, string(key))?.let(::visible) == true
                            }
                        }
                    }
                    // The old toolbar squeezed the title even though the page and its real controls loaded.
                    val width = capture.onMain { label(child.window.decorView, title)?.width ?: 0 }
                    instrumentation.sendStatus(0, Bundle().apply {
                        putInt("agentTitleWidthPx", width)
                        putString("agentHomeState", state)
                    })
                    capture.captureActivity(child, id)
                    if (id == "settings-agent") {
                        check(width > 0 && state == "mcp_no_connections") { "Agent access home did not bind." }
                    }
                    capture.onMain { (child as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed() }
                    await("return to settings") { capture.onMain { host.takeIf { it.window.decorView.hasWindowFocus() && child.isDestroyed } } }
                }
            }
        } finally {
            assertNoActivities()
            session.close()
        }
    }

    private fun checkFolderActions(host: ManageFoldersActivity, capture: WindowCapture) {
        val decor = host.window.decorView
        val more = host.getString(androidx.appcompat.R.string.abc_action_menu_overflow_description)
        val overflow = await("folder settings overflow") { capture.onMain { label(decor, more)?.takeIf(::visible) } }
        capture.onMain { tap(host, decor, overflow) }
        val clear = host.getString(R.string.folder_settings_clear_local_folder_action)
        val menu = await("focused folder action menu") {
            capture.onMain {
                WindowInspector.getGlobalWindowViews().singleOrNull { root ->
                    root !== decor && root.display?.displayId == decor.display?.displayId &&
                        root.context.packageName == context.packageName && root.hasWindowFocus() && visible(root) &&
                        label(root, clear)?.let(::visible) == true
                }
            }
        }
        capture.captureViewWindow(host, menu, "manage-folder-options")
        capture.onMain { tap(host, menu, checkNotNull(label(menu, clear))) }
        val dialog = await("retained clear folder confirmation") {
            capture.onMain {
                val nav = host.supportFragmentManager.findFragmentById(R.id.nav_host_fragment)
                nav?.childFragmentManager?.fragments?.filterIsInstance<ConfirmationDialogFragment>()
                    ?.singleOrNull { it.activity === host && it.targetFragment is FolderSettingsFragment }
                    ?.dialog?.takeIf { it.isShowing && it.window?.decorView?.hasWindowFocus() == true }
            }
        }
        capture.captureDialog(host, dialog, "manage-folder-clear-confirmation")
        capture.onMain {
            val sheet = checkNotNull(dialog.window).decorView
            tap(host, sheet, checkNotNull(label(sheet, string("cancel_action"))))
        }
        await("folder clear cancelled") { capture.onMain { host.takeIf { !dialog.isShowing && decor.hasWindowFocus() } } }
    }

    private fun assertNoActivities() = instrumentation.runOnMainSync {
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        check(Stage.values().filter { it != Stage.DESTROYED }.all { s ->
            monitor.getActivitiesInStage(s).none { it.packageName == context.packageName }
        })
    }

    private fun string(name: String) = context.getString(context.resources.getIdentifier(name, "string", context.packageName).also { check(it != 0) })

    private fun label(view: View, wanted: String): View? {
        if (!view.isShown) return null
        val text = when (view) {
            is TextView -> view.text
            is ParagraphView -> view.getText()
            else -> null
        }
        if (text?.toString() == wanted || view.contentDescription?.toString() == wanted) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) label(view.getChildAt(i), wanted)?.let { return it }
        return null
    }

    private fun visible(v: View) = v.width > 0 && v.height > 0 && v.isAttachedToWindow && v.isShown && v.getGlobalVisibleRect(Rect())

    private fun tap(owner: Activity, decor: View, target: View) {
        IsolatedVisualDisplay.beforeLocalInput(owner, decor)
        check(target.rootView === decor)
        val rect = Rect()
        check(target.getLocalVisibleRect(rect))
        val position = IntArray(2).also(target::getLocationInWindow)
        val origin = IntArray(2).also(decor::getLocationInWindow)
        val x = position[0] - origin[0] + rect.exactCenterX()
        val y = position[1] - origin[1] + rect.exactCenterY()
        check(x in 0f..decor.width.toFloat() && y in 0f..decor.height.toFloat())
        val t = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(t, SystemClock.uptimeMillis(), action, x, y, 0)
            try {
                e.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                check(decor.dispatchTouchEvent(e))
            } finally { e.recycle() }
        }
    }

    private fun <T : Any> await(description: String, find: () -> T?): T {
        val deadline = SystemClock.uptimeMillis() + 10_000
        do {
            find()?.let { return it }
            SystemClock.sleep(32)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Timed out waiting for $description.")
    }
}
