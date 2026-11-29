package app.smallthings.email.legacy.ui.settings.account

import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.core.view.descendants
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.preference.ListPreference
import androidx.preference.PreferenceViewHolder
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.android.account.AccountOverviewChoice
import app.smallthings.email.core.android.account.AccountOverviewChoiceField
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.settings.api.AccountAvatarEditor
import app.smallthings.email.feature.account.storage.mapper.AvatarDataMapper
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.TestApp
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.controller.push.PushController
import app.smallthings.email.legacy.notification.NotificationSettingsUpdater
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.legacy.ui.settings.general.reverbDropdownOwner
import app.smallthings.email.legacy.ui.test.R as TestR
import java.time.Duration
import java.util.concurrent.ExecutorService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import net.thunderbird.components.core.outcome.Outcome
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.components.NativeMaterialButtonView

@Config(sdk = [28], qualifiers = "w360dp-h480dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class AccountSettingsNavigationTest : LegacyMailRobolectricTest() {
    private val account = FakeLegacyAccount.create(name = "Original")
    private var failPictureChoice = false
    private var holdSettingsSaves = false
    private val heldSettingsSaves = ArrayDeque<Runnable>()
    private val saveExecutor = object : ExecutorService by DirectExecutorService() {
        override fun execute(command: Runnable) {
            if (holdSettingsSaves) heldSettingsSaves.addLast(command) else command.run()
        }
    }
    private var pictureChoiceAttempts = 0
    private val accounts = object : FakeLegacyAccountManager(listOf(account)) {
        override fun saveOverviewChoiceSync(
            accountId: AccountId,
            field: AccountOverviewChoiceField,
            displayed: AccountOverviewChoice,
            value: String,
        ): Boolean {
            if (field == AccountOverviewChoiceField.SHOW_PICTURES) {
                pictureChoiceAttempts++
                if (failPictureChoice) {
                    failPictureChoice = false
                    error("Synthetic storage rejection")
                }
            }
            return super.saveOverviewChoiceSync(accountId, field, displayed, value)
        }
    }
    private val folderResult = CompletableDeferred<Outcome<List<RemoteFolder>, FolderError>>()
    private val folderQuery = object : RemoteFolderQueryRepository {
        override suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError> {
            check(accountId == account.id)
            return folderResult.await()
        }
    }
    private lateinit var launch: Intent
    private var controller: ActivityController<AccountSettingsActivity>? = null
    private val activity get() = requireNotNull(controller).get()
    private val fragments get() = activity.supportFragmentManager
    private val menu get() = activity.findViewById<NativeMailToolbar>(R.id.toolbar).menu

    @Before
    fun open() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        loadKoinModules(module {
            single<LegacyAccountManager> { accounts }
            single<PushController> { mock() }
            single<ThemeManager> { mock { on { appThemeResourceId } doReturn TestR.style.Theme_ComposerDraftTest_Light } }
            single<MessagingController> {
                mock {
                    on { supportsFolderSubscriptions(account.id) } doReturn true
                    on { isMoveCapable(account.id) } doReturn true
                }
            }
            viewModel { AccountSettingsViewModel(accounts, folderQuery, mock(), Dispatchers.Main.immediate) }
            single {
                AccountSettingsDataStoreFactory(
                    accounts, lazyOf(mock()), saveExecutor, mock(), mock(), mock(), TestApp.logger,
                )
            }
            single<Vibrator> { mock() }
            single<NotificationSettingsUpdater> { mock() }
            single<AvatarDataMapper> { mock { on { toDomain(any()) } doReturn Avatar.Monogram(account.id, "VM") } }
            single<AccountAvatarEditor> { mock { on { attach(any(), any(), any(), any()) } doReturn {} } }
        })
        launch = Intent(context, AccountSettingsActivity::class.java).putExtra("accountUuid", account.id.toString())
        controller = Robolectric.buildActivity(AccountSettingsActivity::class.java, launch).setup().visible()
    }

    @After
    fun close() {
        controller?.pause()?.stop()?.destroy()
    }

    @Test
    fun failedPictureChoiceKeepsTheStoredSelectionAndRetriesTheSameChoice() {
        val preference = picturePreference()
        assertEquals(account.showPictures.name, preference.value)
        failPictureChoice = true

        val next = selectNextPictureChoice(preference)
        await { retryButton() != null && pictureChoiceAttempts == 1 }
        assertEquals(account.showPictures, accounts.findById(account.id)?.showPictures)
        assertEquals(account.showPictures.name, preference.value)
        val oldRetry = requireNotNull(retryButton())
        assertTrue(oldRetry.performClick())
        await { pictureChoiceAttempts == 2 && preference.value == next.name }
        assertEquals(next, accounts.findById(account.id)?.showPictures)
        assertEquals(1, accounts.savedAccounts.size)
        oldRetry.performClick()
        assertEquals(2, pictureChoiceAttempts)
    }

    @Test
    fun acceptedPictureChoiceStillPersistsAfterItsScreenIsDestroyed() {
        holdSettingsSaves = true
        val next = selectNextPictureChoice(picturePreference())
        await { heldSettingsSaves.size == 1 }
        assertEquals(account.showPictures, accounts.findById(account.id)?.showPictures)

        replaceSettingsActivity()
        assertEquals(account.showPictures.name, picturePreference().value)
        heldSettingsSaves.removeFirst().run()
        await { pictureChoiceAttempts == 1 && picturePreference().value == next.name }
        assertEquals(next, accounts.findById(account.id)?.showPictures)
        assertEquals(1, accounts.savedAccounts.size)
    }

    @Test
    fun failedChoiceFromDestroyedScreenDoesNotInstallRetryOnItsReplacement() {
        holdSettingsSaves = true
        failPictureChoice = true
        val next = selectNextPictureChoice(picturePreference())
        await { heldSettingsSaves.size == 1 }

        replaceSettingsActivity()
        heldSettingsSaves.removeFirst().run()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
        assertEquals(1, pictureChoiceAttempts)
        assertEquals(account.showPictures.name, picturePreference().value)
        assertEquals(account.showPictures, accounts.findById(account.id)?.showPictures)
        assertEquals(null, retryButton())

        holdSettingsSaves = false
        assertEquals(next, selectNextPictureChoice(picturePreference()))
        await { pictureChoiceAttempts == 2 && picturePreference().value == next.name }
        assertEquals(next, accounts.findById(account.id)?.showPictures)
        assertEquals(1, accounts.savedAccounts.size)
    }

    private fun replaceSettingsActivity() {
        requireNotNull(controller).pause().stop().destroy()
        controller = Robolectric.buildActivity(AccountSettingsActivity::class.java, launch).setup().visible()
    }

    private fun picturePreference(): ListPreference =
        requireNotNull(section("main").findPreference("show_pictures_enum"))

    private fun retryButton() = (activity.window.decorView as ViewGroup).descendants
        .filterIsInstance<NativeMaterialButtonView>().singleOrNull {
            it.isShown && it.createAccessibilityNodeInfo()?.contentDescription ==
                activity.getString(R.string.account_overview_choice_retry)
        }

    private fun selectNextPictureChoice(preference: ListPreference): ShowPictures {
        requireNotNull(controller).windowFocusChanged(true)
        val list = section("main").listView
        val layout = list.layoutManager as LinearLayoutManager
        val index = (list.adapter as PreferencePositionCallback).getPreferenceAdapterPosition(preference.key)
        check(index >= 0)
        fun trigger() = (list.findViewHolderForAdapterPosition(index)?.itemView as? ViewGroup)?.descendants
            ?.filterIsInstance<NativeDropdown<*>>()?.singleOrNull()
        val window = activity.window.decorView as ViewGroup
        val next = ShowPictures.entries.first { it.name != preference.value }
        val label = preference.entries[preference.findIndexOfValue(next.name)]
        fun option() = window.descendants.filterIsInstance<NativeDropdown<*>>().singleOrNull {
            it !== trigger() && it.isShown && it.isFocusable &&
                it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES &&
                it.createAccessibilityNodeInfo().contentDescription == label
        }
        layout.scrollToPositionWithOffset(index, list.height / 3)
        await { trigger()?.let { it.width > 0 && it.isShown } == true }
        assertTrue(requireNotNull(trigger()).performClick())
        await { option() != null }
        assertTrue(requireNotNull(option()).performClick())
        return next
    }

    @Test
    fun overviewDropdownSurvivesTheRealItemCacheUntilPoolRecycleOrViewDestruction() {
        val list = section("main").listView
        val adapter = requireNotNull(list.adapter)
        val layout = list.layoutManager as LinearLayoutManager
        val position = (adapter as PreferencePositionCallback).getPreferenceAdapterPosition("show_pictures_enum")
        check(position >= 0)
        fun moveTo(index: Int) {
            layout.scrollToPositionWithOffset(index, 0)
            await { !list.isLayoutRequested && list.findViewHolderForAdapterPosition(index) != null }
        }
        fun holder() = list.findViewHolderForAdapterPosition(position) as PreferenceViewHolder
        fun trigger(holder: PreferenceViewHolder) = (holder.itemView as ViewGroup).descendants
            .filterIsInstance<NativeDropdown<*>>().single()

        list.setItemViewCacheSize(adapter.itemCount)
        moveTo(position)
        val cached = holder()
        val field = trigger(cached)
        moveTo(adapter.itemCount - 1)
        await { !field.isAttachedToWindow }
        assertFalse(field.performClick())
        moveTo(position)
        assertSame(cached, holder())
        assertSame(field, trigger(cached))

        // Disable layout prefetch as well as the item cache so a detach really enters the pool.
        layout.isItemPrefetchEnabled = false
        list.recycledViewPool.setMaxRecycledViews(cached.itemViewType, 0)
        list.setItemViewCacheSize(0)
        moveTo(adapter.itemCount - 1)
        await { cached.reverbDropdownOwner() == null }
        assertFalse(field.performClick())
        moveTo(position)
        val last = holder()
        val replacement = trigger(last)
        assertNotSame(field, replacement)
        requireNotNull(controller).pause().stop().destroy()
        controller = null
        assertEquals(null, last.reverbDropdownOwner())
        assertFalse(replacement.performClick())
    }

    @Test
    fun popRestoresTheSameListPositionWithCurrentSummariesTitleAndMenu() {
        val root = section("main")
        val list = root.listView
        val adapter = requireNotNull(list.adapter)
        val layout = list.layoutManager as LinearLayoutManager
        val link = (adapter as PreferencePositionCallback).getPreferenceAdapterPosition("notifications")
        layout.scrollToPositionWithOffset(link, 0)
        await { list.findViewHolderForAdapterPosition(link) != null && !list.isLayoutRequested }
        val position = layout.findFirstVisibleItemPosition()
        val top = requireNotNull(layout.findViewByPosition(position)).top

        var titleAtChildStart: CharSequence? = null
        val callbacks = object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentStarted(fm: FragmentManager, f: Fragment) {
                if (f is AccountSettingsFragment && f.preferenceScreen.key == "notifications") {
                    titleAtChildStart = activity.title
                }
            }
        }
        fragments.registerFragmentLifecycleCallbacks(callbacks, false)
        activity.showSettingsScreen(root, "notifications")
        activity.showSettingsScreen(root, "folders")
        val child = section("notifications")
        fragments.unregisterFragmentLifecycleCallbacks(callbacks)
        assertEquals(child.preferenceScreen.title, titleAtChildStart)
        assertEquals(1, fragments.backStackEntryCount)
        assertTrue(root.isHidden)
        assertFalse(list.isShown)
        assertEquals(Lifecycle.State.STARTED, root.viewLifecycleOwner.lifecycle.currentState)
        assertSame(list, root.listView)
        activity.showSettingsScreen(root, "folders")
        fragments.executePendingTransactions()
        assertEquals(1, fragments.backStackEntryCount)
        assertEquals(child.preferenceScreen.title, activity.title)
        await { menu.findItem(R.id.delete_account) == null }
        accounts.updateSync(account.id) {
            it.copy(name = "Changed", profile = it.profile.copy(name = "Changed"), showPictures = ShowPictures.ALWAYS)
        }

        activity.onBackPressedDispatcher.onBackPressed()
        assertSame(root, section("main"))
        await { menu.findItem(R.id.delete_account)?.isVisible == true }
        assertSame(list, root.listView)
        assertSame(adapter, list.adapter)
        assertEquals(position, layout.findFirstVisibleItemPosition())
        assertEquals(top, requireNotNull(layout.findViewByPosition(position)).top)
        assertEquals(root.preferenceScreen.title, activity.title)
        assertEquals("Changed", root.findPreference<AccountNamePreference>("account_description")?.text)
        assertEquals(ShowPictures.ALWAYS.name, root.findPreference<ListPreference>("show_pictures_enum")?.value)
    }

    @Test
    fun restoringSavedActivityWithCoveredOverviewResumesOnlyTheChildUntilBack() {
        val first = section("main")
        activity.showSettingsScreen(first, "notifications")
        section("notifications")
        val state = Bundle()
        requireNotNull(controller).pause().stop().saveInstanceState(state).destroy()
        controller = Robolectric.buildActivity(AccountSettingsActivity::class.java, launch)
        requireNotNull(controller).create(state).start().restoreInstanceState(state).postCreate(state)
            .resume().postResume().visible()

        val child = section("notifications")
        val root = fragments.fragments.filterIsInstance<AccountSettingsFragment>().single { it.preferenceScreen.key == "main" }
        assertNotSame(first, root)
        assertTrue(root.isHidden)
        assertEquals(Lifecycle.State.STARTED, root.viewLifecycleOwner.lifecycle.currentState)
        assertEquals(child.preferenceScreen.title, activity.title)
        assertEquals(1, fragments.backStackEntryCount)
        activity.onBackPressedDispatcher.onBackPressed()
        assertSame(root, section("main"))
        await { menu.findItem(R.id.delete_account)?.isVisible == true }
        assertEquals(root.preferenceScreen.title, activity.title)
        assertEquals(0, fragments.backStackEntryCount)
    }

    @Test
    @Config(qualifiers = "w360dp-h504dp")
    fun failedFolderLoadKeepsRetryFullyAtTopOfAnIdleList() {
        val folders = openFolderLoading()
        val list = folders.listView
        val layout = list.layoutManager as LinearLayoutManager
        val originalFirst = requireNotNull(layout.findViewByPosition(0))
        assertEquals(list.paddingTop, originalFirst.top)
        assertFalse(list.canScrollVertically(-1))
        assertEquals(-1, folderPosition(folders, "retry_special_folders"))

        failFolderQuery(folders)

        val retry = requireNotNull(list.findViewHolderForAdapterPosition(0)?.itemView)
        assertEquals(list.paddingTop, retry.top)
        assertEquals(0, layout.findFirstCompletelyVisibleItemPosition())
        assertFalse(list.canScrollVertically(-1))
    }

    @Test
    @Config(qualifiers = "w360dp-h360dp")
    fun failedFolderLoadDoesNotJumpADeliberatelyScrolledListToRetry() {
        val folders = openFolderLoading()
        val list = folders.listView
        val layout = list.layoutManager as LinearLayoutManager
        layout.scrollToPositionWithOffset(folderPosition(folders, "drafts_folder"), 0)
        await {
            !list.isLayoutRequested && list.canScrollVertically(-1) && layout.findFirstVisibleItemPosition() > 0
        }
        val prior = layout.findFirstVisibleItemPosition()
        val priorTop = requireNotNull(layout.findViewByPosition(prior)).top

        failFolderQuery(folders)

        assertTrue(list.canScrollVertically(-1))
        assertEquals(prior + 1, layout.findFirstVisibleItemPosition())
        assertEquals(priorTop, requireNotNull(layout.findViewByPosition(prior + 1)).top)
    }

    private fun openFolderLoading(): AccountSettingsFragment {
        activity.showSettingsScreen(section("main"), "folders")
        val folders = section("folders")
        val title = activity.getString(R.string.special_folders_loading)
        await {
            !folders.listView.isLayoutRequested &&
                folders.findPreference<ListPreference>("auto_select_folder")?.summary?.toString() == title
        }
        return folders
    }

    private fun failFolderQuery(folders: AccountSettingsFragment) {
        check(folderResult.complete(Outcome.Failure(FolderError.Unavailable)))
        val title = activity.getString(R.string.special_folders_unavailable)
        await {
            folderPosition(folders, "retry_special_folders") == 0 &&
                !folders.listView.isLayoutRequested && !folders.listView.isAnimating &&
                folders.findPreference<ListPreference>("auto_select_folder")?.summary?.toString() == title
        }
    }

    private fun folderPosition(folders: AccountSettingsFragment, key: String) =
        (folders.listView.adapter as PreferencePositionCallback).getPreferenceAdapterPosition(key)

    private fun section(key: String): AccountSettingsFragment {
        fun active() = fragments.fragments.filterIsInstance<AccountSettingsFragment>().singleOrNull {
            it.isResumed && it.isVisible && it.preferenceScreen.key == key && it.listView.childCount > 0
        }
        await { active() != null }
        return requireNotNull(active())
    }

    private fun await(ready: () -> Boolean) {
        repeat(120) {
            if (ready()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
        assertTrue("Account settings state did not settle", ready())
    }
}
