package app.smallthings.email.visual

import android.view.View
import android.view.ViewGroup
import androidx.core.view.GravityCompat
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.drawerlayout.widget.DrawerLayout
import androidx.navigation.fragment.NavHostFragment
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.ui.managefolders.ManageFoldersActivity
import app.smallthings.email.legacy.ui.managefolders.ManageFoldersFragment
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DrawerManageFoldersBehaviorTest {
    @Test
    fun folderSettingsLaunchRestoresOneTargetAndBackReturnsToItsAccountList() =
        MailBehaviorFixture.run("folder-settings-direct-entry") {
            val folderId = checkNotNull(manager.findAll().single { it.id == second }.inboxFolderId)
            val original = launch(ManageFoldersActivity.folderSettingsIntent(context, second, folderId)) as ManageFoldersActivity
            val taskId = original.taskId

            fun awaitPage(page: Int, previous: ManageFoldersActivity? = null): ManageFoldersActivity {
                var found: ManageFoldersActivity? = null
                until("selected native folder page") { capture.onMain {
                    val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<ManageFoldersActivity>().singleOrNull { it !== previous && it.taskId == taskId }
                        ?: return@onMain false
                    IsolatedVisualDisplay.checkActivity(activity)
                    val nav = activity.supportFragmentManager.fragments.filterIsInstance<NavHostFragment>().single().navController
                    val args = nav.currentBackStackEntry?.arguments
                    if (nav.currentDestination?.id != page || args?.getString("account") != second.toString() ||
                        (page == res("folderSettingsScreen") && args?.getLong("folderId") != folderId) ||
                        !activity.window.decorView.hasWindowFocus()) return@onMain false
                    found = activity
                    true
                } }
                return checkNotNull(found)
            }

            val settings = res("folderSettingsScreen")
            val folders = res("manageFoldersScreen")
            awaitPage(settings)
            capture.onMain { IsolatedVisualDisplay.checkActivity(original); original.recreate() }
            val restored = awaitPage(settings, original)
            capture.onMain {
                IsolatedVisualDisplay.beforeLocalInput(restored, restored.window.decorView)
                restored.onBackPressedDispatcher.onBackPressed()
            }
            awaitPage(folders)
            capture.onMain { IsolatedVisualDisplay.checkActivity(restored); restored.recreate() }
            finish(awaitPage(folders, restored))
        }

    @Test
    fun selectedMailboxOpensItsOwnFolderManagerAndReturns() =
        MailBehaviorFixture.run("drawer-manage-folders-entry") {
            val home = launch(homeIntent) as MessageHomeActivity
            val decor = home.window.decorView as ViewGroup
            val drawer = capture.onMain { home.findViewById<DrawerLayout>(res("navigation_drawer_layout")) }
            val manage = string("navigation_drawer_dropdown_action_manage_folders")
            fun panel() = drawer.children.filterIsInstance<ViewGroup>().single {
                (it.layoutParams as DrawerLayout.LayoutParams).gravity != 0
            }
            fun open() {
                capture.onMain {
                    IsolatedVisualDisplay.beforeLocalInput(home, decor)
                    if (!drawer.isDrawerOpen(GravityCompat.START)) drawer.openDrawer(GravityCompat.START)
                }
                until("open owned navigation drawer") { capture.onMain { drawer.isDrawerOpen(GravityCompat.START) } }
            }
            // Match the released two-account inbox before moving to the other mailbox.
            until("populated primary two-account inbox and mailbox subtitle") { capture.onMain {
                val toolbar = home.findViewById<ViewGroup>(res("toolbar"))
                val list = home.findViewById<RecyclerView>(res("message_list"))
                toolbar != null && label(toolbar, "Visual Mail") != null && list != null &&
                    label(list, "Localpart of email address exceeds 64 characters") != null &&
                    home.window.decorView.hasWindowFocus()
            } }
            capture.captureActivity(home, "home-multi-account-overview")
            // Pick the second account first, so a default-account launch cannot pass.
            open()
            tap(home, decor) { panel().descendants.firstOrNull { visible(it) && text(it) == "Visual Mail" &&
                generateSequence(it.parent as? View) { v -> v.parent as? View }.none { v -> v is RecyclerView } } }
            tap(home, decor) {
                val list = panel().descendants.filterIsInstance<RecyclerView>().singleOrNull {
                    it.id == res("navigation_drawer_native_list") && visible(it)
                }
                list?.let { label(it, "Work Mail") }
            }
            until("account selection closes drawer") { capture.onMain { !drawer.isDrawerVisible(GravityCompat.START) } }
            open()
            until("selected mailbox and manage folders action") { capture.onMain {
                label(panel(), "Work Mail") != null && label(panel(), manage) != null
            } }
            capture.captureActivity(home, "drawer-manage-selected-account")
            tap(home, decor) { label(panel(), manage) }

            var retained: ManageFoldersActivity? = null
            until("same-task synthetic folder manager") { capture.onMain {
                val child = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<ManageFoldersActivity>().singleOrNull { it.taskId == home.taskId }
                    ?: return@onMain false
                IsolatedVisualDisplay.checkChild(home, child, ManageFoldersActivity::class.java.name)
                check(child.intent.getStringExtra("account") == second.toString())
                val nav = child.supportFragmentManager.fragments.filterIsInstance<NavHostFragment>().singleOrNull()
                val screen = nav?.childFragmentManager?.primaryNavigationFragment as? ManageFoldersFragment
                val list = child.findViewById<RecyclerView>(res("folderList"))
                if (screen?.arguments?.getString(ManageFoldersFragment.EXTRA_ACCOUNT) != second.toString() ||
                    list == null || label(list, "Inbox") == null || !child.window.decorView.hasWindowFocus()) return@onMain false
                retained = child
                true
            } }
            val child = checkNotNull(retained)
            capture.captureActivity(child, "drawer-manage-owned-folder-list")
            capture.onMain {
                IsolatedVisualDisplay.beforeLocalInput(child, child.window.decorView)
                child.onBackPressedDispatcher.onBackPressed()
            }
            until("folder manager back returns to its original mailbox") { capture.onMain {
                child.isDestroyed && !home.isFinishing && decor.hasWindowFocus() &&
                    label(decor, "Work Mail") != null
            } }
            finish(home)
        }
}
