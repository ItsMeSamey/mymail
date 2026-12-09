package app.smallthings.email.legacy.activity

import android.os.Looper
import android.view.KeyEvent
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.mailstore.CreateFolderInfo
import app.smallthings.email.compat.legacy.mailstore.FolderSettings
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.navigation.drawer.api.NavigationDrawer
import app.smallthings.email.feature.navigation.drawer.dropdown.ui.DrawerViewModel
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.ui.messagelist.LegacyMessageListFragment
import app.smallthings.email.readerdiagnostic.DigestCssHost
import app.smallthings.email.readerdiagnostic.DigestCssLibrary
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEqualTo
import assertk.assertions.isTrue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.koin.androidx.viewmodel.ext.android.getViewModel
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(application = WireReopenApplication::class, sdk = [35], qualifiers = "w411dp-h820dp-mdpi",
    instrumentedPackages = ["org.smallthingz.blitz"], shadows = [DigestCssHost::class, DigestCssLibrary::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class HomeChooserShortcutTest {
    @Test fun hardwareShortcutsLeaveTheBrowsedMailboxAloneUntilThePickerCloses() {
        val app = ApplicationProvider.getApplicationContext<WireReopenApplication>()
        val graph = GlobalContext.get()
        val manager = graph.get<LegacyAccountManager>()
        val email = "chooser@example.invalid"
        val account = graph.get<AccountDefaultsProvider>().applyDefaults(UiFakeLegacyAccount.create(
            email = email, identities = listOf(Identity(email = email)),
        )).copy(automaticCheckIntervalMinutes = -1, folderSyncMode = FolderMode.NONE, folderPushMode = FolderMode.NONE,
            isNotifyNewMail = false, isNotifySync = false, isFinishedSetup = false)
        val folder = runBlocking {
            manager.create(account)
            val store = graph.get<MessageStoreManager>().getMessageStore(account.id)
            val id = store.createFolders(listOf(CreateFolderInfo("INBOX", "Inbox", FolderType.INBOX,
                FolderSettings(25, true, false, false, false, false)))).single()
            checkNotNull(manager.update(account.id) { it.copy(isFinishedSetup = true, inboxFolderId = id, autoExpandFolderId = id) })
            id
        }
        val search = LocalMessageSearch().apply { addAccountId(account.id); addAllowedFolder(folder) }
        val intent = MessageHomeActivity.intentDisplaySearch(app, search, true, false, false)
        Robolectric.buildActivity(MessageHomeActivity::class.java, intent).setup().visible().use { owner ->
            owner.windowFocusChanged(true)
            val home = owner.get()
            val host = home.findViewById<ViewGroup>(android.R.id.content)
            val drawer = ReflectionHelpers.getField<NavigationDrawer>(home, "navigationDrawer")
            val list = home.supportFragmentManager.findFragmentById(R.id.message_list_container) as LegacyMessageListFragment
            fun sort() = ReflectionHelpers.getField<Any>(list, "sortType")
            fun key(code: Int) {
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    home.dispatchKeyEvent(KeyEvent(action, code))
                }
            }

            val drawerModel = home.getViewModel<DrawerViewModel>()
            await { host.hasWindowFocus() && host.width > 0 && drawerModel.state.value.accounts.size == 2 &&
                drawerModel.state.value.selectedAccountId == account.id }
            drawer.open()
            await { drawer.isOpen && host.childCount > 1 && host.getChildAt(host.childCount - 1).hasFocus() }
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            val original = sort()
            key(KeyEvent.KEYCODE_O)
            assertThat(sort()).isEqualTo(original)
            assertThat(drawer.isOpen).isTrue()
            key(KeyEvent.KEYCODE_ESCAPE)
            await { !drawer.isOpen }
            key(KeyEvent.KEYCODE_O)
            assertThat(sort()).isNotEqualTo(original)
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Home chooser failed to reach its next state" }
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            Thread.sleep(4)
        }
    }
}
