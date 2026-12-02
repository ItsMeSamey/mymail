package app.smallthings.email.legacy.activity

import android.app.Activity
import android.content.Intent
import android.view.Menu
import android.view.View
import android.widget.PopupMenu
import app.smallthings.email.android.R
import app.smallthings.email.app.common.feature.account.usecase.DefaultGetDefaultAccountId
import app.smallthings.email.app.common.startup.DefaultStartupRouter
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.UnifiedAccountId
import app.smallthings.email.feature.account.usecase.GetDefaultAccountId
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.ReaderTestApp
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.search.isUnified
import app.smallthings.email.legacy.ui.base.AppLanguageManager
import app.smallthings.email.legacy.ui.fab.NativeComposeButton
import app.smallthings.email.legacy.ui.messagelist.DefaultFolderProvider
import app.smallthings.email.legacy.ui.messagelist.LegacyMessageListFragment
import app.smallthings.email.legacy.ui.messageview.MessageViewContainerFragment
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@Config(sdk = [28], application = ReaderTestApp::class)
class UnifiedInboxLaunchTest : LegacyUiRobolectricTest() {
    @Test
    fun coldLauncherUsesFirstFinishedAccountAndHonorsShortcutAndRestoredFolder() {
        val pending = UiFakeLegacyAccount.create().copy(isFinishedSetup = false)
        val ready = UiFakeLegacyAccount.create(id = AccountIdFactory.create()).copy(isFinishedSetup = true)
        val second = ready.copy(id = AccountIdFactory.create(), autoExpandFolderId = 42L)
        val accounts = FakeLegacyAccountManager(listOf(pending, ready, second))
        loadKoinModules(module {
            single<AppLanguageManager> { mock() }
            single<LegacyAccountManager> { accounts }
            single<GetDefaultAccountId> { DefaultGetDefaultAccountId(accounts) }
            single { DefaultFolderProvider(mock(), accounts) }
            single<CoreResourceProvider> { mock {
                on { unifiedInboxTitle() } doReturn "Unified Inbox"
                on { unifiedInboxDetail() } doReturn "All inboxes"
            } }
        })
        val launcher = Robolectric.buildActivity(Activity::class.java).setup().get()
        DefaultStartupRouter(accounts, mock()).routeToNextScreen(launcher)
        val launch = shadowOf(launcher).nextStartedActivity
        assertThat(launch.component?.className).isEqualTo(MessageHomeActivity::class.java.name)
        val home = Robolectric.buildActivity(MessageHomeActivity::class.java, launch).get()
        fun enter(intent: Intent) {
            assertThat(ReflectionHelpers.callInstanceMethod<Boolean>(home, "decodeExtras", ClassParameter.from(Intent::class.java, intent))).isTrue()
        }
        fun search() = ReflectionHelpers.getField<LocalMessageSearch>(home, "search")
        fun active() = ReflectionHelpers.getField<LegacyAccount>(home, "account")
        enter(launch)
        assertThat(search().isUnified).isTrue()
        assertThat(active().id).isEqualTo(ready.id)
        enter(MessageHomeActivity.shortcutIntentForAccount(launcher, second.id.toString()))
        assertThat(active().id).isEqualTo(second.id)
        assertThat(search().folderIds.single()).isEqualTo(42L)
        val savedFolder = search()
        enter(MessageHomeActivity.shortcutIntent(launcher, UnifiedAccountId, FolderType.INBOX))
        assertThat(search().isUnified).isTrue()
        assertThat(active().id).isEqualTo(second.id)
        ReflectionHelpers.callInstanceMethod<Unit>(home, "initializeFromLocalSearch", ClassParameter.from(LocalMessageSearch::class.java, savedFolder))
        assertThat(active().id).isEqualTo(second.id)
        assertThat(search().folderIds.single()).isEqualTo(42L)
    }

    @Test
    fun splitHidesOnlyTheMatchingListComposeAndRestoresBothListPresentations() {
        loadKoinModules(module { single<AppLanguageManager> { mock() } })
        val home = Robolectric.buildActivity(MessageHomeActivity::class.java).get()
        val list = LegacyMessageListFragment()
        val reader = mock<MessageViewContainerFragment>()
        val account = UiFakeLegacyAccount.create()
        val different = AccountIdFactory.create()
        val fab = NativeComposeButton(home)
        ReflectionHelpers.setField(home, "messageListFragment", list)
        ReflectionHelpers.setField(home, "messageViewContainerFragment", reader)
        ReflectionHelpers.setField(home, "displayMode", MessageHomeActivity.DisplayMode.SPLIT_VIEW)
        ReflectionHelpers.setField(list, "account", account)
        ReflectionHelpers.setField(list, "isSingleAccountMode", true)
        ReflectionHelpers.setField(list, "floatingActionButton", fab)

        val menu = PopupMenu(home, View(home)).menu
        val compose = menu.add(Menu.NONE, R.id.compose, Menu.NONE, R.string.compose_action)
        fun hasMenuCompose(): Boolean {
            ReflectionHelpers.setField(list, "isShowFloatingActionButton", false)
            ReflectionHelpers.callInstanceMethod<Unit>(list, "prepareComposeMenu", ClassParameter.from(Menu::class.java, menu))
            return compose.isVisible
        }

        whenever(reader.inlineComposeAccountId()).thenReturn(account.id)
        home.refreshSplitComposeActions()
        assertThat(fab.visibility).isEqualTo(View.GONE)
        assertThat(hasMenuCompose()).isFalse()

        whenever(reader.inlineComposeAccountId()).thenReturn(different)
        home.refreshSplitComposeActions()
        assertThat(fab.visibility).isEqualTo(View.VISIBLE)
        assertThat(hasMenuCompose()).isTrue()

        ReflectionHelpers.setField(list, "isSingleAccountMode", false)
        whenever(reader.inlineComposeAccountId()).thenReturn(account.id)
        home.refreshSplitComposeActions()
        assertThat(fab.visibility).isEqualTo(View.VISIBLE)
        assertThat(hasMenuCompose()).isTrue()

        ReflectionHelpers.setField(list, "isSingleAccountMode", true)
        ReflectionHelpers.setField(home, "messageViewContainerFragment", null)
        home.refreshSplitComposeActions()
        assertThat(fab.visibility).isEqualTo(View.VISIBLE)
        assertThat(hasMenuCompose()).isTrue()
    }
}
