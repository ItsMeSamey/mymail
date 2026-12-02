package app.smallthings.email.legacy.ui.settings.account

import android.app.Application
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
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
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.android.account.AccountOverviewChoiceField
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.settings.api.AccountAvatarEditor
import app.smallthings.email.feature.account.storage.mapper.AvatarDataMapper
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.LegacyUiTestApp
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.controller.push.PushController
import app.smallthings.email.legacy.notification.NotificationSettingsUpdater
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.legacy.ui.settings.general.reverbDropdownOwner
import java.time.Duration
import java.util.concurrent.ExecutorService
import kotlin.math.abs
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
import org.junit.Rule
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
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.components.NativeMaterialButtonView

@Config(sdk = [28], qualifiers = "w360dp-h480dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class AccountSettingsNavigationTest : LegacyUiRobolectricTest() {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()
    private var previousFramePause = false
    private var previousFrameDelay = Duration.ZERO
    private val account = UiFakeLegacyAccount.create(name = "Original")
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
        previousFramePause = ShadowChoreographer.isPaused()
        previousFrameDelay = ShadowChoreographer.getFrameDelay()
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        ShadowChoreographer.setPaused(true)
        val context = ApplicationProvider.getApplicationContext<Application>()
        loadKoinModules(module {
            single<LegacyAccountManager> { accounts }
            single<PushController> { mock() }
            single<ThemeManager> { mock { on { appThemeResourceId } doReturn R.style.Theme_Email_Light } }
            single<MessagingController> {
                mock {
                    on { supportsFolderSubscriptions(account.id) } doReturn true
                    on { isMoveCapable(account.id) } doReturn true
                }
            }
            viewModel { AccountSettingsViewModel(accounts, folderQuery, mock(), Dispatchers.Main.immediate) }
            single {
                AccountSettingsDataStoreFactory(
                    accounts, lazyOf(mock()), saveExecutor, mock(), mock(), mock(), LegacyUiTestApp.logger,
                )
            }
            single<Vibrator> { mock() }
            single<NotificationSettingsUpdater> { mock() }
            single<AvatarDataMapper> { mock { on { toDomain(any()) } doReturn Avatar.Monogram(account.id, "VM") } }
            single<AccountAvatarEditor> { mock { on { attach(any(), any(), any(), any()) } doReturn {} } }
        })
        launch = Intent(context, AccountSettingsActivity::class.java).putExtra("accountUuid", account.id.toString())
        openSettingsActivity()
    }

    private fun openSettingsActivity() {
        controller = Robolectric.buildActivity(AccountSettingsActivity::class.java, launch)
        requireNotNull(controller).setup().visible()
        focusSettingsWindow()
    }

    private fun focusSettingsWindow() {
        await("Account settings window did not attach") { activity.window.decorView.isAttachedToWindow }
        requireNotNull(controller).windowFocusChanged(true)
    }

    @After
    fun close() {
        try {
            controller?.pause()?.stop()?.destroy()
        } finally {
            ShadowChoreographer.setFrameDelay(previousFrameDelay)
            ShadowChoreographer.setPaused(previousFramePause)
        }
    }

    @Test
    fun failedPictureChoiceKeepsTheStoredSelectionAndRetriesTheSameChoice() {
        val preference = picturePreference()
        assertEquals(account.showPictures.name, preference.value)
        assertPictureChoiceOnReopen(preference)
        assertEquals(0, pictureChoiceAttempts)
        assertTrue(accounts.savedAccounts.isEmpty())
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
        assertPictureChoiceOnReopen(preference)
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
        assertPictureChoiceOnReopen(picturePreference())
        assertEquals(1, pictureChoiceAttempts)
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
        assertPictureChoiceOnReopen(picturePreference())
        assertEquals(2, pictureChoiceAttempts)
    }

    private fun replaceSettingsActivity() {
        requireNotNull(controller).pause().stop().destroy()
        openSettingsActivity()
    }

    private fun picturePreference(): ListPreference =
        requireNotNull(section("main").findPreference("show_pictures_enum"))

    private fun retryButton() = (activity.window.decorView as ViewGroup).descendants
        .filterIsInstance<NativeMaterialButtonView>().singleOrNull {
            it.isShown && it.createAccessibilityNodeInfo()?.contentDescription ==
                activity.getString(R.string.account_overview_choice_retry)
        }

    private fun selectNextPictureChoice(preference: ListPreference): ShowPictures {
        val original = requireNotNull(preference.value)
        val next = ShowPictures.entries.first { it.name != original }
        val initialIndex = preference.findIndexOfValue(original)
        val targetIndex = preference.findIndexOfValue(next.name)
        check(initialIndex >= 0 && targetIndex >= 0)
        val step = if (targetIndex > initialIndex) 1 else -1
        val action = if (step == 1) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val attempts = pictureChoiceAttempts
        val queued = heldSettingsSaves.size
        val saved = accounts.savedAccounts.size
        val wheel = openPictureWheel(preference)
        var index = initialIndex
        while (index != targetIndex) {
            val actions = requireNotNull(wheel.picker.createAccessibilityNodeInfo()).actionList
            assertTrue("The account wheel must offer the next browse action", actions.any { it.id == action })
            assertTrue(wheel.picker.performAccessibilityAction(action, null))
            index += step
            val label = preference.entries[index].toString()
            await("Account wheel did not reveal the draft '$label' at its anchor") {
                wheel.rowAtAnchor()?.let { !it.isSelected && it.choiceLabel() == label } == true
            }
        }
        assertEquals("Browsing should keep the preference unchanged", original, preference.value)
        assertEquals(original, accounts.findById(account.id)?.showPictures?.name)
        assertEquals(attempts, pictureChoiceAttempts)
        assertEquals(queued, heldSettingsSaves.size)
        assertEquals(saved, accounts.savedAccounts.size)
        tapOutsidePictureWheel(wheel)
        return next
    }

    private fun assertPictureChoiceOnReopen(preference: ListPreference) {
        tapOutsidePictureWheel(openPictureWheel(preference))
    }

    private fun openPictureWheel(preference: ListPreference): PictureWheel {
        val list = section("main").listView
        val layout = list.layoutManager as LinearLayoutManager
        val adapter = requireNotNull(list.adapter) as PreferencePositionCallback
        val index = adapter.getPreferenceAdapterPosition(preference.key)
        check(index >= 0)
        fun holder() = list.findViewHolderForAdapterPosition(index) as? PreferenceViewHolder
        fun trigger() = (holder()?.itemView as? ViewGroup)?.descendants
            ?.filterIsInstance<NativeDropdown<*>>()?.singleOrNull()
        val window = activity.window.decorView as ViewGroup
        requireNotNull(controller).windowFocusChanged(true)
        layout.scrollToPositionWithOffset(index, list.height / 3)
        await("Account picture dropdown trigger did not become fully visible") {
            val field = trigger()
            val rect = Rect()
            field != null && field.isAttachedToWindow && field.isShown && field.getGlobalVisibleRect(rect) &&
                rect.width() == field.width && rect.height() == field.height &&
                !field.isLayoutRequested && !list.isLayoutRequested && !list.hasPendingAdapterUpdates() &&
                list.itemAnimator?.isRunning != true && window.hasWindowFocus()
        }
        val field = requireNotNull(trigger())
        val owner = requireNotNull(holder()?.reverbDropdownOwner())
        val anchor = field.screenBounds()
        assertTrue(field.performClick())
        val title = preference.title.toString()
        fun pane() = window.descendants.filterIsInstance<ViewGroup>().singleOrNull {
            it.accessibilityPaneTitle?.toString() == title && it.isVisibleInWindow() &&
                it.windowToken === window.windowToken
        }
        await("No attached account dropdown pane opened after tapping '$title'") {
            owner.isExpanded && pane() != null
        }
        val popup = requireNotNull(pane())
        val picker = popup.descendants.filterIsInstance<ViewGroup>().single {
            it.createAccessibilityNodeInfo()?.className == "android.widget.NumberPicker"
        }
        val wheel = PictureWheel(popup, picker, anchor)
        val currentIndex = preference.findIndexOfValue(preference.value)
        check(currentIndex >= 0)
        val savedLabel = preference.entries[currentIndex].toString()
        val scrim = (0 until popup.childCount).map(popup::getChildAt).single {
            it.isClickable && it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val opacity = window.context.reverbUiEnvironment().appearance.anchoredDropdown.scrimOpacity
        await("Account dropdown did not expose the saved '$savedLabel' at its anchor", details = {
            val rows = picker.descendants.filterIsInstance<NativeDropdown<*>>().joinToString {
                "${it.choiceLabel()} selected=${it.isSelected} bounds=${it.screenBounds()}"
            }
            "anchor=$anchor, scrim=${scrim.alpha}/$opacity, rows=[$rows]"
        }) {
            wheel.rowAtAnchor()?.let { it.isSelected && it.choiceLabel() == savedLabel } == true &&
                abs(scrim.alpha - opacity) <= .0001f
        }
        return wheel
    }

    private fun tapOutsidePictureWheel(wheel: PictureWheel) {
        val pane = wheel.pane
        val overlay = pane.screenBounds()
        val picker = wheel.picker.screenBounds()
        val x = when {
            picker.left > overlay.left + 1 -> 1f
            picker.right < overlay.right - 1 -> pane.width - 1f
            else -> error("Account dropdown must leave a visible scrim tap target")
        }
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, x, pane.height / 2f, 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                assertTrue("The real dropdown pane rejected a scrim touch event", pane.dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
        await("A complete scrim tap did not dismiss the account dropdown") { !pane.isAttachedToWindow }
    }

    private data class PictureWheel(val pane: ViewGroup, val picker: ViewGroup, val anchor: Rect) {
        fun rowAtAnchor() = picker.descendants.filterIsInstance<NativeDropdown<*>>().singleOrNull {
            it.isVisibleInWindow() && it.isEnabled && it.isFocusable &&
                it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_YES &&
                it.windowToken === pane.windowToken && it.screenBounds() == anchor
        }
    }

    private companion object {
        fun View.isVisibleInWindow() = isAttachedToWindow && isShown && getGlobalVisibleRect(Rect())

        fun View.screenBounds(): Rect {
            val location = IntArray(2).also(::getLocationOnScreen)
            return Rect(location[0], location[1], location[0] + width, location[1] + height)
        }

        fun NativeDropdown<*>.choiceLabel() = createAccessibilityNodeInfo()?.contentDescription?.toString()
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
        focusSettingsWindow()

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

    private fun await(
        reason: String = "Account settings state did not settle",
        details: () -> String = { "" },
        ready: () -> Boolean,
    ) {
        repeat(120) {
            if (ready()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
        if (!ready()) throw AssertionError("$reason ${details()}".trimEnd())
    }
}
