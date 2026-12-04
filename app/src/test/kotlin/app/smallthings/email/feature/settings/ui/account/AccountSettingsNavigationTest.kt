package app.smallthings.email.legacy.ui.settings.account

import android.animation.Animator
import android.animation.AnimatorInflater
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.util.Log
import android.widget.FrameLayout
import androidx.activity.BackEventCompat
import androidx.preference.Preference
import androidx.preference.TwoStatePreference
import androidx.recyclerview.widget.ConcatAdapter
import app.smallthings.email.compat.legacy.ui.folder.DisplayFolder
import app.smallthings.email.compat.legacy.ui.folder.DisplayFolderRepository
import app.smallthings.email.compat.legacy.ui.folder.FolderIconProvider
import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase.PollingReconciliation
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsOptionsMapper
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsViewModel
import app.smallthings.email.legacy.ui.managefolders.ManageFoldersFragment
import app.smallthings.email.legacy.ui.managefolders.ManageFoldersViewModel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.widget.EditText
import android.widget.TextView
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.validation.input.StringInputField
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.account.server.settings.domain.usecase.ValidateServer.ValidateServerError
import app.smallthings.email.compat.feature.account.server.settings.ui.common.ServerSettingsLoadState
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.FakeIncomingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsScreen
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.FakeOutgoingServerSettingsViewModel
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsScreen
import org.openintents.openpgp.OpenPgpApiManager
import org.openintents.openpgp.util.OpenPgpApi
import smallthingz.ui.text.view.ParagraphView
import java.io.File
import android.app.Application
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.MenuItem
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.ancestors
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.preference.ListPreference
import androidx.recyclerview.widget.RecyclerView
import androidx.preference.PreferenceViewHolder
import androidx.preference.PreferenceGroup.PreferencePositionCallback
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.android.account.AccountOverviewChoice
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.android.testing.advancePausedFrames
import app.smallthings.email.core.android.account.AccountOverviewChoiceField
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings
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
import app.smallthings.email.legacy.ui.base.toolbar.NativeSearchView
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.legacy.ui.settings.general.ReverbDropdownPreference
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
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLog
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.smallthingz.ui.NativeChoiceField
import app.smallthings.email.legacy.ui.settings.general.PortableChoicePreference
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeExpansionView
import org.smallthingz.ui.SettingsActionRow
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
    private val displayCatalog = MutableStateFlow(emptyList<DisplayFolder>())
    private var displayFolders: List<DisplayFolder>
        get() = displayCatalog.value
        set(value) { displayCatalog.value = value }
    private var moveCapable = true
    private var supportsSubscriptions = true
    private var failDisplayRead = false
    private var displayReads = 0
    private var catalogReads = 0
    private var folderResult = CompletableDeferred<Outcome<List<RemoteFolder>, FolderError>>()
    private val folderQuery = object : RemoteFolderQueryRepository {
        override suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError> {
            check(accountId == account.id)
            catalogReads++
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
                    on { supportsFolderSubscriptions(account.id) } doAnswer { supportsSubscriptions }
                    on { isMoveCapable(account.id) } doAnswer { moveCapable }
                }
            }
            viewModel { AccountSettingsViewModel(accounts, folderQuery, mock(), Dispatchers.Main.immediate) }
            single {
                AccountSettingsDataStoreFactory(
                    accounts, lazyOf(mock()), saveExecutor, mock(), mock(), mock(), LegacyUiTestApp.logger,
                )
            }
            single {
                FetchingMailSettingsOptionsMapper(object : StringsResourceManager {
                    override fun stringResource(resourceId: Int) = context.getString(resourceId)
                    override fun stringResource(resourceId: Int, vararg formatArgs: Any?) =
                        context.getString(resourceId, *formatArgs)
                })
            }
            viewModel {
                FetchingMailSettingsViewModel(
                    account.id, LegacyUiTestApp.logger,
                    getAccountName = { flowOf(Outcome.success(account.profile.name)) },
                    getLegacyAccount = { Outcome.success(account) }, updateFetchingMailSettings = mock(),
                    pollingReconciliation = mock<PollingReconciliation> {
                        on { observePendingFrequency(account.id) } doReturn flowOf(null)
                    },
                    fetchingMailSettingsOptionsMapper = get(),
                )
            }
            single { FolderNameFormatter(context.resources) }
            single { FolderIconProvider() }
            viewModel {
                ManageFoldersViewModel(mock<DisplayFolderRepository> {
                    on { getDisplayFoldersFlow(account.id, true) } doReturn flow {
                        displayReads++
                        if (failDisplayRead) throw java.io.IOException("Synthetic catalog failure")
                        emitAll(displayCatalog)
                    }
                })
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
            // Deliver window-job cancellation before Robolectric clears the paused main queue.
            shadowOf(Looper.getMainLooper()).idle()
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

    private fun openPictureWheel(preference: ListPreference, screen: AccountSettingsFragment = section("main")): PictureWheel {
        val list = screen.listView
        val layout = list.layoutManager as LinearLayoutManager
        val adapter = (list.adapter as? ConcatAdapter)?.adapters?.firstOrNull() ?: requireNotNull(list.adapter)
        val positions = adapter as PreferencePositionCallback
        fun index() = positions.getPreferenceAdapterPosition((preference.parent as? FolderAssignmentsPreference)?.key ?: preference.key)
        await("Visible dropdown did not enter the current preference adapter", details = {
            "key=${preference.key}, visible=${preference.isVisible}, enabled=${preference.isEnabled}, index=${index()}"
        }) { preference.isVisible && preference.isEnabled && index() >= 0 && !list.hasPendingAdapterUpdates() }
        fun holder() = list.findViewHolderForAdapterPosition(index()) as? PreferenceViewHolder
        fun trigger() = holder()?.let { fieldRoot(it, preference) }?.descendants
            ?.mapNotNull { if (it is NativeChoiceField) it.getChildAt(0) else it as? NativeDropdown<*> }?.singleOrNull()
        val window = activity.window.decorView as ViewGroup
        requireNotNull(controller).windowFocusChanged(true)
        layout.scrollToPositionWithOffset(index(), list.height / 3)
        if (preference.parent is FolderAssignmentsPreference) {
            await {
                val expansion = (holder()?.itemView as? ViewGroup)?.descendants?.filterIsInstance<NativeExpansionView>()?.singleOrNull()
                trigger()?.height?.let { it > 0 } == true && expansion?.content?.view?.height == expansion?.height &&
                    expansion?.content?.view?.alpha == 1f && !list.isLayoutRequested
            }
            val nested = requireNotNull(trigger())
            nested.requestRectangleOnScreen(Rect(0, 0, nested.width, nested.height), true)
        }
        await("Dropdown ${preference.key} did not become fully visible") {
            val field = trigger()
            val rect = Rect()
            field != null && field.isAttachedToWindow && field.isShown && field.getGlobalVisibleRect(rect) &&
                rect.width() == field.width && rect.height() == field.height &&
                !field.isLayoutRequested && !list.isLayoutRequested && !list.hasPendingAdapterUpdates() &&
                list.itemAnimator?.isRunning != true && window.hasWindowFocus()
        }
        val field = requireNotNull(trigger())
        val owner = holder()?.reverbDropdownOwner()
        val anchor = field.screenBounds()
        assertTrue(field.performClick())
        val title = preference.title.toString()
        fun pane() = window.descendants.filterIsInstance<ViewGroup>().singleOrNull {
            it.accessibilityPaneTitle?.toString() == title && it.isVisibleInWindow() &&
                it.windowToken === window.windowToken
        }
        await("No attached account dropdown pane opened after tapping '$title'") {
            (owner?.isExpanded == true || (preference as? PortableChoicePreference)?.isExpanded == true) && pane() != null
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
            val rows = picker.descendants.filter { it is NativeDropdown<*> || it.createAccessibilityNodeInfo().className == "android.widget.Button" }.joinToString {
                "${it.choiceLabel()} selected=${it.isSelected} bounds=${it.screenBounds()}"
            }
            "anchor=$anchor, scrim=${scrim.alpha}/$opacity, rows=[$rows]"
        }) {
            wheel.rowAtAnchor()?.let { it.isSelected && it.choiceLabel() == savedLabel } == true &&
                abs(scrim.alpha - (if (preference is PortableChoicePreference) 1f else opacity)) <= .0001f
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
        fun rowAtAnchor() = picker.descendants.filter { it is NativeDropdown<*> || it.createAccessibilityNodeInfo().className == "android.widget.Button" }.singleOrNull {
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

        fun View.choiceLabel() = createAccessibilityNodeInfo()?.contentDescription?.toString()
    }

    @Test
    fun accountToolbarStagesAvatarChoiceAndRetiresItWhenRosterChanges() {
        val second = UiFakeLegacyAccount.create(id = AccountIdFactory.create(), name = account.profile.name, email = account.email)
            .let { it.copy(profile = it.profile.copy(avatar = it.profile.avatar.copy(avatarMonogram = "BX"))) }
        val window = activity.window.decorView as ViewGroup
        val heading = activity.findViewById<AccountSelectionSpinner>(R.id.accountSpinner)
        fun key(pane: ViewGroup, code: Int) {
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                assertTrue(pane.dispatchKeyEvent(KeyEvent(action, code)))
            }
        }
        val overview = section("main")
        await("Overview toolbar did not bind its title and delete action") {
            activity.title == overview.preferenceScreen.title && menu.findItem(R.id.delete_account)?.isVisible == true
        }
        fun stageSecond(branch: String): ViewGroup {
            accounts.replace(second)
            fun trigger() = heading.children.filterIsInstance<org.smallthingz.ui.AnchoredChoiceHeading>().singleOrNull { it.isClickable }
            var stableFrames = 0
            var lastBounds: Rect? = null
            await("Registered account heading did not settle after binding both accounts") {
                val field = trigger()
                val bounds = field?.screenBounds()
                val ready = field != null && field.isVisibleInWindow() && field.isEnabled &&
                    !field.isLayoutRequested && !window.isLayoutRequested && window.hasWindowFocus()
                stableFrames = if (ready && bounds == lastBounds) stableFrames + 1 else 0
                lastBounds = bounds
                stableFrames >= 2
            }
            val field = requireNotNull(trigger())
            assertTrue(field.descendants.filterIsInstance<NativeAvatarView>().single().isShown)
            assertTrue(field.performClick())
            fun choices(pane: ViewGroup): List<ViewGroup> {
                val wheel = pane.getChildAt(1) as? ViewGroup ?: return emptyList()
                return wheel.children.filterIsInstance<ViewGroup>().filter { row ->
                    row.children.any { it is NativeAvatarView }
                }.toList()
            }
            fun pane() = window.descendants.filterIsInstance<ViewGroup>().singleOrNull {
                it.accessibilityPaneTitle != null && it.isVisibleInWindow() &&
                    choices(it).count { row -> row.choiceLabel() != null } == 2
            }
            await("Account heading did not open its two-option choice pane") { pane() != null }
            val popup = requireNotNull(pane())
            val rows = choices(popup)
            val current = rows.single { it.isSelected }
            val other = rows.single { !it.isSelected }
            assertTrue(current.choiceLabel() != other.choiceLabel())
            for (row in rows) {
                assertTrue(row.choiceLabel().orEmpty().contains(account.email))
                val avatar = row.children.filterIsInstance<NativeAvatarView>().single()
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, avatar.importantForAccessibility)
            }
            val scrim = popup.children.single { it.isClickable && it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO }
            val opacity = window.context.reverbUiEnvironment().appearance.anchoredDropdown.scrimOpacity
            fun details() = "attached=${popup.isAttachedToWindow} anchor=$lastBounds now=${field.screenBounds()} " +
                "scrim=${scrim.alpha}/$opacity selected=${current.screenBounds()} second=${other.screenBounds()}"
            await("Account wheel did not finish opening", ::details) {
                popup.isVisibleInWindow() && current.isFocusable && current.isVisibleInWindow() &&
                    abs(scrim.alpha * ((scrim.background as android.graphics.drawable.ColorDrawable).alpha / 255f) - opacity) < .01f
            }
            val slot = current.screenBounds()
            val anchor = field.screenBounds()
            val safe = Rect().also { popup.getWindowVisibleDisplayFrame(it) }
            assertTrue(safe.intersect(popup.screenBounds()))
            val alignedLeft = if (field.layoutDirection == View.LAYOUT_DIRECTION_RTL) anchor.right - slot.width() else anchor.left
            assertEquals(alignedLeft.coerceIn(safe.left, safe.right - slot.width()), slot.left)
            assertEquals(maxOf(anchor.top, safe.top), slot.top)
            assertTrue(Rect.intersects(anchor, slot))
            captureAccountFrame("settings-account-avatars-open-$branch", window)
            assertTrue("Open account frame lost its window: ${details()}", popup.isVisibleInWindow())
            assertEquals(anchor, field.screenBounds())
            assertEquals(slot, current.screenBounds())
            for ((index, row) in listOf(current, other).withIndex()) {
                val spoken = requireNotNull(row.choiceLabel())
                val suffix = "(${index + 1})"
                assertTrue("Spoken account choice must include $suffix", spoken.endsWith(suffix))
                val text = row.descendants.filterIsInstance<TextView>().single { it.isShown && it.text == spoken }
                val lines = requireNotNull(text.layout)
                val last = lines.lineCount - 1
                assertEquals("Duplicate account labels must wrap visibly", 2, lines.lineCount)
                assertEquals("The final disambiguator must be drawn", 0, lines.getEllipsisCount(last))
                assertEquals(spoken.length, lines.getLineEnd(last))
                assertEquals(last, lines.getLineForOffset(spoken.lastIndexOf(suffix)))
                assertTrue(text.isVisibleInWindow() && row.screenBounds().contains(text.screenBounds()))
            }
            assertEquals(listOf("TE", "BX"), listOf(current, other).map { row ->
                val avatar = row.children.filterIsInstance<NativeAvatarView>().single()
                assertTrue(avatar.isVisibleInWindow() && row.screenBounds().contains(avatar.screenBounds()))
                assertTrue(visibleLabels(row).any { it.second == row.choiceLabel() })
                visibleLabels(avatar).single().second
            })
            key(popup, if (rows.indexOf(current) < rows.indexOf(other)) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP)
            await("Second account did not become the actionable wheel row", ::details) {
                popup.isVisibleInWindow() && other.isFocusable && other.isVisibleInWindow() &&
                    other.screenBounds() == slot && !other.isSelected && current.isSelected
            }
            assertEquals(null, shadowOf(activity).peekNextStartedActivity())
            return popup
        }
        val escaped = stageSecond("escape")
        key(escaped, KeyEvent.KEYCODE_ESCAPE)
        await { !escaped.isAttachedToWindow }
        assertEquals(null, shadowOf(activity).peekNextStartedActivity())

        val removed = stageSecond("roster-removal")
        accounts.remove(second.id)
        await("Removing a staged account left its window active") { !removed.isAttachedToWindow }
        assertEquals(null, shadowOf(activity).peekNextStartedActivity())

        val committed = stageSecond("back")
        key(committed, KeyEvent.KEYCODE_BACK)
        await { shadowOf(activity).peekNextStartedActivity() != null }
        val intent = shadowOf(activity).nextStartedActivity
        assertEquals(AccountSettingsActivity::class.java.name, intent.component?.className)
        assertEquals(second.id.toString(), intent.getStringExtra("accountUuid"))
        assertEquals(null, shadowOf(activity).peekNextStartedActivity())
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
            .filterIsInstance<NativeChoiceField>().single().getChildAt(0)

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
    fun replyQuotingStyleDiscardsEscapeAndPersistsBackAcrossRecreation() {
        fun quoteChoice() = requireNotNull(section("main").findPreference<ListPreference>("quote_style"))
        val preference = quoteChoice()
        val original = account.quoteStyle.name
        val target = preference.entryValues.map(CharSequence::toString).single { it != original }
        val targetIndex = preference.findIndexOfValue(target)
        val action = if (targetIndex > preference.findIndexOfValue(original))
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        fun browseAndClose(key: Int) {
            val wheel = openPictureWheel(preference)
            assertTrue(wheel.picker.performAccessibilityAction(action, null))
            await { wheel.rowAtAnchor()?.choiceLabel() == preference.entries[targetIndex].toString() }
            assertEquals(original, accounts.findById(account.id)?.quoteStyle?.name)
            assertTrue(wheel.pane.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)))
            assertTrue(wheel.pane.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key)))
            await { !wheel.pane.isAttachedToWindow }
        }

        browseAndClose(KeyEvent.KEYCODE_ESCAPE)
        assertEquals(original, preference.value)
        assertEquals(original, accounts.findById(account.id)?.quoteStyle?.name)
        browseAndClose(KeyEvent.KEYCODE_BACK)
        await { accounts.findById(account.id)?.quoteStyle?.name == target }
        replaceSettingsActivity()
        assertEquals(target, quoteChoice().value)
        tapOutsidePictureWheel(openPictureWheel(quoteChoice()))
        assertEquals(target, accounts.findById(account.id)?.quoteStyle?.name)
    }

    @Test
    fun captureAccountVisualAcceptance() {
        val root = section("main")
        val list = root.listView
        val layout = list.layoutManager as LinearLayoutManager
        fun at(key: String): View {
            val pos = (list.adapter as PreferencePositionCallback).getPreferenceAdapterPosition(key)
            check(pos >= 0) { key }
            layout.scrollToPositionWithOffset(pos, 0)
            await { !list.isLayoutRequested && list.findViewHolderForAdapterPosition(pos) != null }
            return requireNotNull(list.findViewHolderForAdapterPosition(pos)).itemView
        }
        at("general")
        captureAccountFrame("home-top", activity.window.decorView)
        val images = requireNotNull(root.findPreference<ListPreference>("show_pictures_enum"))
        val imageRow = at(images.key)
        val labels = visibleLabels(imageRow)
        assertEquals(labels.toString(), 1, labels.count { it.second == images.entry.toString() })
        at("composition_defaults")
        captureAccountFrame("home-composition", activity.window.decorView)
        at("account_notify")
        captureAccountFrame("home-middle", activity.window.decorView)
        val frequency = requireNotNull(root.findPreference<ListPreference>("account_check_frequency"))
        val never = activity.getString(R.string.account_settings_options_mail_check_frequency_never)
        assertEquals(never, frequency.summary)
        assertEquals(listOf(never), visibleLabels(at(frequency.key)).map { it.second }.filter { it == never })
        assertEquals(0, accounts.findById(account.id)?.automaticCheckIntervalMinutes)
        accounts.updateSync(account.id) { it.copy(automaticCheckIntervalMinutes = 37) }
        await { frequency.value == "37" }
        assertEquals(activity.resources.getQuantityString(R.plurals.account_setup_options_email_check_frequency_minutes, 37, 37), frequency.summary)
        assertEquals(37, accounts.findById(account.id)?.automaticCheckIntervalMinutes)
        at("send_client_info")
        captureAccountFrame("home-client-id-enabled", activity.window.decorView)
        at("openpgp_provider")
        captureAccountFrame("home-bottom-encryption-off", activity.window.decorView)

        val provider = installTestCryptoProvider()
        accounts.updateSync(account.id) {
            it.copy(openPgpProvider = provider, openPgpKey = 42L,
                identities = listOf(Identity(name = "Fixture", email = "fixture@example.test")))
        }
        val adapter = list.adapter as PreferencePositionCallback
        await {
            root.findPreference<TwoStatePreference>("openpgp_provider")?.isChecked == true &&
                adapter.getPreferenceAdapterPosition("autocrypt_transfer") >= 0
        }
        at("autocrypt_transfer")
        at("openpgp_provider")
        captureAccountFrame("home-encryption-enabled", activity.window.decorView)
        at("autocrypt_transfer")
        captureAccountFrame("home-encryption-options", activity.window.decorView)
        captureServerForms("standard")
    }

    @Test
    @Config(qualifiers = "ar-rEG-ldrtl-w320dp-h640dp")
    fun captureAccountVisualAcceptanceLargeRtl() {
        captureServerForms("large-rtl", large = true)

        loadKoinModules(module {
            single<ThemeManager> { mock { on { appThemeResourceId } doReturn R.style.Theme_Email_Dark } }
        })
        replaceSettingsActivity()
        section("main")
        assertTrue(activity.reverbUiEnvironment().darkTheme)
        captureAccountFrame("home-dark", activity.window.decorView)
        val view = IncomingServerSettingsScreen(activity, activity, {}, {},
            FakeIncomingServerSettingsViewModel(InteractionMode.Edit, IncomingServerSettingsContract.State(
                server = StringInputField("", ValidateServerError.EmptyServer),
                username = StringInputField("fixture@example.test"), password = StringInputField("fixture-only"),
            )))
        activity.setContentView(view)
        await { view.isLaidOut && view.width > 0 }
        val password = (view as ViewGroup).descendants.filterIsInstance<EditText>().single { it.text.toString() == "fixture-only" }
        assertTrue(password.transformationMethod is android.text.method.PasswordTransformationMethod)
        assertTrue(view.context.reverbUiEnvironment().darkTheme)
        captureAccountFrame("incoming-dark-field-error", activity.window.decorView)
    }

    @Suppress("DEPRECATION")
    private fun captureServerForms(size: String, large: Boolean = false) {
        val context = activity
        val resources = context.resources
        val previous = Configuration(resources.configuration)
        try {
            if (large) resources.updateConfiguration(Configuration(previous).apply { fontScale = 2f }, resources.displayMetrics)
            for (incoming in listOf(true, false)) {
                val side = if (incoming) "incoming" else "outgoing"
                for (phase in listOf("loaded", "field-error", "loading", "retry")) {
                    val load = when (phase) {
                        "loading" -> ServerSettingsLoadState.Loading
                        "retry" -> ServerSettingsLoadState.Failed
                        else -> ServerSettingsLoadState.Ready
                    }
                    val server = if (phase == "field-error") StringInputField("", ValidateServerError.EmptyServer)
                        else StringInputField("$side.example.test")
                    val username = StringInputField("fixture@example.test")
                    val password = StringInputField("fixture-only")
                    val view = if (incoming) IncomingServerSettingsScreen(context, context, {}, {},
                        FakeIncomingServerSettingsViewModel(InteractionMode.Edit,
                            IncomingServerSettingsContract.State(server = server, username = username, password = password, loadState = load)))
                    else OutgoingServerSettingsScreen(context, context, {}, {},
                        FakeOutgoingServerSettingsViewModel(InteractionMode.Edit,
                            OutgoingServerSettingsContract.State(server = server, username = username, password = password, loadState = load)))
                    if (large) view.layoutDirection = View.LAYOUT_DIRECTION_RTL
                    context.setContentView(view)
                    await { view.isLaidOut && view.width > 0 && view.height > 0 }
                    captureAccountFrame("$side-$size-$phase", context.window.decorView)
                    if (phase == "loaded") {
                        val editors = (view as ViewGroup).descendants.filterIsInstance<EditText>().toList()
                        val host = editors.single { it.text.toString() == server.value }
                        val port = editors.single { it.id == host.nextFocusForwardId }
                        val group = host.ancestors.filterIsInstance<NativeGroupLayout>().first()
                        assertSame(group, port.ancestors.filterIsInstance<NativeGroupLayout>().first())
                        assertEquals(android.text.InputType.TYPE_CLASS_NUMBER, port.inputType and android.text.InputType.TYPE_MASK_CLASS)
                        assertTrue(host.width > 0 && port.width > 0)
                        val user = editors.single { it.text.toString() == username.value }
                        val secret = editors.single { it.text.toString() == password.value }
                        assertEquals(secret.id, user.nextFocusForwardId)
                        assertTrue(secret.transformationMethod is android.text.method.PasswordTransformationMethod)
                        assertTrue(secret.requestFocus())
                        secret.setSelection(3)
                        secret.requestRectangleOnScreen(Rect(0, 0, secret.width, secret.height), true)
                        await { secret.isFocused && secret.getGlobalVisibleRect(Rect()) }
                        assertEquals(3, secret.selectionStart)
                        captureAccountFrame("$side-$size-password-focused", context.window.decorView)
                    }
                }
            }
        } finally {
            if (large) resources.updateConfiguration(previous, resources.displayMetrics)
        }
    }

    private fun visibleLabels(view: View): List<Pair<Rect, String>> {
        val children = (view as? ViewGroup)?.descendants ?: emptySequence()
        return (sequenceOf(view) + children).mapNotNull { child ->
            val bounds = Rect()
            if (!child.isShown || !child.getGlobalVisibleRect(bounds)) return@mapNotNull null
            val text = when (child) {
                is EditText -> null
                is ParagraphView -> child.getText()
                is TextView -> child.text?.toString()
                else -> null
            }
            text?.takeIf(String::isNotBlank)?.let { bounds to it }
        }.toList()
    }

    private fun settleAccountWindow(view: View) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
        var settled = 0
        await {
            val ready = view.isLaidOut && !view.isLayoutRequested
            settled = if (ready) settled + 1 else 0
            settled >= 3
        }
    }

    private fun captureAccountFrame(name: String, view: View) {
        val dir = System.getenv("MAIL_ACCOUNT_CAPTURE_DIR")?.let(::File) ?: return
        settleAccountWindow(view)
        dir.mkdirs()
        File(dir, "$name.txt").writeText(visibleLabels(view).joinToString("\n") { (bounds, label) -> "$bounds $label" })
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        try {
            view.draw(Canvas(bitmap))
            File(dir, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun unavailableStoredClientProfileKeepsItsLabelAndRegistration() {
        val choice = requireNotNull(section("main").findPreference<ListPreference>("account_client_identity"))
        accounts.updateSync(account.id) { current ->
            val server = current.incomingServerSettings
            current.copy(incomingServerSettings = server.copy(extra = server.extra +
                (ImapStoreSettings.CLIENT_ID_PRESET_KEY to "imported-profile")))
        }
        await { choice.value == "imported-profile" }
        assertEquals(activity.getString(R.string.account_settings_client_identity_unknown), choice.summary)
        assertFalse(choice.entryValues.any { it == "imported-profile" })
        assertEquals("imported-profile", accounts.findById(account.id)?.incomingServerSettings?.extra?.get(ImapStoreSettings.CLIENT_ID_PRESET_KEY))
    }

    @Test
    fun folderScreenHasOneVisibleLoadingLabel() {
        val folders = openFolderLoading()
        val loading = activity.getString(R.string.special_folders_loading)
        await { visibleLabels(folders.listView).any { it.second == loading } }
        assertEquals(1, visibleLabels(folders.listView).count { it.second == loading })
    }

    @Test
    fun folderRoleCandidatesFollowCatalogRefreshAndExternalRoleChanges() {
        val screen = openFolderLoading()
        requireNotNull(screen.findPreference<Preference>("folder_assignments")).performClick()
        val archive = requireNotNull(screen.findPreference<ListPreference>("archive_folder"))
        val startFolder = requireNotNull(screen.findPreference<ListPreference>("auto_select_folder"))
        val old = RemoteFolder(id = 2, serverId = "archive", name = "Archive", type = FolderType.ARCHIVE)
        val replacement = old.copy(id = 3, serverId = "new-archive", name = "New archive")
        folderResult.complete(Outcome.Success(listOf(old)))
        await { "MANUAL|2" in archive.entryValues && "MANUAL|2" in startFolder.entryValues }
        accounts.updateSync(account.id) { it.copy(archiveFolderSelection = SpecialFolderSelection.MANUAL, archiveFolderId = 2) }
        await { archive.value == "MANUAL|2" }
        assertEquals(1, catalogReads)

        folderResult = CompletableDeferred()
        accounts.updateSync(account.id) {
            it.copy(lastFolderListRefreshTime = it.lastFolderListRefreshTime + 1,
                archiveFolderId = 3, autoExpandFolderId = 3)
        }
        await { catalogReads == 2 && !archive.isEnabled && !startFolder.isEnabled }
        folderResult.complete(Outcome.Success(listOf(replacement)))
        await { "MANUAL|3" in archive.entryValues && "MANUAL|3" in startFolder.entryValues }
        assertFalse("MANUAL|2" in archive.entryValues)
        assertFalse("MANUAL|2" in startFolder.entryValues)
        assertEquals("MANUAL|3", archive.value)
        assertEquals("MANUAL|3", startFolder.value)
        assertEquals(2, catalogReads)

        folderResult = CompletableDeferred()
        accounts.updateSync(account.id) {
            it.copy(lastFolderListRefreshTime = it.lastFolderListRefreshTime - 1,
                archiveFolderId = 2, autoExpandFolderId = 2)
        }
        await { catalogReads == 3 && !archive.isEnabled && !startFolder.isEnabled }
        folderResult.complete(Outcome.Success(listOf(old)))
        await { "MANUAL|2" in archive.entryValues && "MANUAL|2" in startFolder.entryValues }
        assertFalse("MANUAL|3" in archive.entryValues)
        assertFalse("MANUAL|3" in startFolder.entryValues)
        assertEquals("MANUAL|2", archive.value)
        assertEquals("MANUAL|2", startFolder.value)
        assertEquals(3, catalogReads)
    }

    @Test
    fun notificationFiltersFollowNewMailOnAccountHome() {
        val root = section("main")
        val notify = requireNotNull(root.findPreference<TwoStatePreference>("account_notify"))
        val own = requireNotNull(root.findPreference<TwoStatePreference>("account_notify_self"))
        assertEquals(null, root.findPreference<Preference>("notifications"))
        notify.performClick()
        await { own.isVisible == notify.isChecked && accounts.findById(account.id)?.isNotifyNewMail == notify.isChecked }
        assertEquals(0, fragments.backStackEntryCount)
    }

    @Test
    @Config(sdk = [35])
    fun predictiveBackOnTheActualDropdownKeepsTheStagedChoiceOnCancelAndSavesItOnlyOnCommit() {
        val owner = section("main")
        val preference = requireNotNull(owner.findPreference<ListPreference>("quote_style"))
        val original = preference.value
        val target = preference.entryValues.map(CharSequence::toString).single { it != original }
        val targetIndex = preference.findIndexOfValue(target)
        val wheel = openPictureWheel(preference)
        val action = if (targetIndex > preference.findIndexOfValue(original)) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        assertTrue(wheel.picker.performAccessibilityAction(action, null))
        await { wheel.rowAtAnchor()?.choiceLabel() == preference.entries[targetIndex].toString() }
        val focus = requireNotNull(wheel.pane.findFocus())
        val dispatcher = activity.onBackPressedDispatcher
        fun event(progress: Float) = BackEventCompat(0f, 10f, progress, BackEventCompat.EDGE_LEFT)
        dispatcher.dispatchOnBackStarted(event(0f))
        dispatcher.dispatchOnBackProgressed(event(.65f))
        assertTrue(wheel.pane.alpha in 0.3f..0.4f)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
        assertTrue(wheel.pane.isAttachedToWindow)
        assertEquals(original, preference.value)
        dispatcher.dispatchOnBackCancelled()
        assertEquals(1f, wheel.pane.alpha)
        assertSame(focus, wheel.pane.findFocus())
        assertEquals(original, accounts.findById(account.id)?.quoteStyle?.name)
        dispatcher.dispatchOnBackStarted(event(0f))
        dispatcher.dispatchOnBackProgressed(event(.75f))
        dispatcher.onBackPressed()
        await { !wheel.pane.isAttachedToWindow && accounts.findById(account.id)?.quoteStyle?.name == target }
        assertSame(owner, section("main"))
        assertEquals(0, fragments.backStackEntryCount)
    }

    private fun <T> sampleRouteAnimationFrames(sample: () -> T): List<T> {
        val frameMillis = ShadowChoreographer.getFrameDelay().toMillis()
        val budgetMillis = 350L
        val frames = buildList {
            repeat((budgetMillis / frameMillis).toInt()) {
                advancePausedFrames(frameMillis)
                add(sample())
            }
        }
        advancePausedFrames(budgetMillis % frameMillis)
        return frames
    }

    @Test
    @Config(sdk = [35])
    fun platformRouteAnimatorStartsAndReversesAnUnstartedSeekInTheFolderWindow() {
        activity.showSettingsScreen(section("main"), "folders")
        section("folders")
        val host = activity.findViewById<FrameLayout>(android.R.id.content)
        fun probe() = View(activity).also { host.addView(it, FrameLayout.LayoutParams(8, 8)) }
        val forwardView = probe()
        val reverseView = probe()
        val events = mutableListOf<String>()
        fun animator(view: View, label: String) = AnimatorSet().apply {
            // FragmentAnim.AnimationOrAnimator.play() wraps the inflated resource in an outer set.
            play(AnimatorInflater.loadAnimator(activity, R.animator.email_route_back_exit))
            setTarget(view)
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationStart(animation: Animator) { events += "$label-start" }
                override fun onAnimationEnd(animation: Animator) { events += "$label-end" }
            })
        }
        val forward = animator(forwardView, "forward")
        val reverse = animator(reverseView, "reverse")
        try {
            await { listOf(forwardView, reverseView).all { it.isLaidOut && it.isVisibleInWindow() && it.hasWindowFocus() } }
            reverse.currentPlayTime = (reverse.totalDuration * .25f).toLong()
            advancePausedFrames(16)
            reverse.currentPlayTime = (reverse.totalDuration * .75f).toLong()
            advancePausedFrames(16)
            val release = reverseView.translationX to reverseView.alpha
            assertFalse("Scrubbing must not start the outer set", reverse.isStarted)
            assertTrue("Control never sought the XML transform: $release", release.first > 0f && release.second > 0f && release.second < 1f)
            // Drive the unstarted set alone first. Starting another animator could wake a stalled frame driver.
            reverse.reverse()
            val reverseFrames = sampleRouteAnimationFrames { reverseView.translationX to reverseView.alpha }
            val reverseState = "running=${reverse.isRunning} started=${reverse.isStarted} time=${reverse.currentPlayTime}"
            forward.start()
            val forwardFrames = sampleRouteAnimationFrames { forwardView.translationX to forwardView.alpha }
            val travel = activity.resources.getDimension(R.dimen.email_route_forward_travel)
            println("SDK35 wrapped folder XML scale=${ValueAnimator.getDurationScale()} events=$events " +
                "release=$release afterReverse=$reverseState reverse=$reverseFrames forward=$forwardFrames")
            assertTrue("Forward XML never advanced through a frame", forwardFrames.any { (x, alpha) ->
                x > 0f && x < travel && alpha > 0f && alpha < 1f
            })
            assertEquals(travel to 0f, forwardFrames.last())
            assertTrue("The unstarted set never animated back from its seek", reverseFrames.any { (x, alpha) ->
                x > 0f && x < release.first && alpha > release.second && alpha < 1f
            })
            assertEquals(listOf(0f to 1f, 0f to 1f), reverseFrames.takeLast(2))
        } finally {
            reverse.cancel()
            forward.cancel()
            host.removeView(reverseView)
            host.removeView(forwardView)
        }
    }

    @Test
    @Config(sdk = [35])
    fun predictiveBackSeeksTheCurrentFolderSettingsWindowAndRestoresTheCoveredAccount() {
        val overview = section("main")
        val list = overview.listView
        val manager = list.layoutManager as LinearLayoutManager
        val position = (list.adapter as PreferencePositionCallback).getPreferenceAdapterPosition("folders")
        manager.scrollToPositionWithOffset(position, 0)
        await { manager.findViewByPosition(position) != null && !list.isLayoutRequested }
        val initialFirst = manager.findFirstVisibleItemPosition()
        activity.showSettingsScreen(overview, "folders")
        val folders = section("folders")
        val visible = folders.requireView()
        val dispatcher = activity.onBackPressedDispatcher
        val looper = shadowOf(Looper.getMainLooper())
        looper.idleFor(Duration.ofMillis(350))
        val folderTitle = folders.preferenceScreen.title
        assertEquals(folderTitle, activity.title)
        val saved = accounts.savedAccounts.size
        val folderReads = catalogReads
        fun assertNoWritesOrReload() {
            assertEquals(saved, accounts.savedAccounts.size)
            assertEquals(folderReads, catalogReads)
            assertEquals(0, pictureChoiceAttempts)
            assertTrue(heldSettingsSaves.isEmpty())
        }
        fun event(progress: Float) = BackEventCompat(0f, 20f, progress, BackEventCompat.EDGE_LEFT)
        fun seek() {
            dispatcher.dispatchOnBackStarted(event(0f))
            looper.idleFor(Duration.ofMillis(32))
            dispatcher.dispatchOnBackProgressed(event(.25f))
            looper.idleFor(Duration.ofMillis(16))
            val first = visible.translationX
            dispatcher.dispatchOnBackProgressed(event(.75f))
            looper.idleFor(Duration.ofMillis(16))
            assertTrue("Back did not seek the visible folder screen", visible.translationX > first && first > 0f)
            assertEquals("Preview changed the toolbar title", folderTitle, activity.title)
            assertEquals(null, menu.findItem(R.id.delete_account))
            assertNoWritesOrReload()
            assertFalse("Covered settings resumed during the gesture", overview.isResumed)
        }
        ShadowLog.setLoggable("FragmentManager", Log.VERBOSE)
        val firstEvent = ShadowLog.getLogsForTag("FragmentManager").size
        var cancelled = 0
        fragments.addOnBackStackChangedListener(object : FragmentManager.OnBackStackChangedListener {
            override fun onBackStackChanged() = Unit
            override fun onBackStackChangeCancelled() { cancelled++ }
        })
        seek()
        val releasedX = visible.translationX
        val releasedAlpha = visible.alpha
        dispatcher.dispatchOnBackCancelled()
        val frames = sampleRouteAnimationFrames { visible.translationX to visible.alpha }
        val trace = "Folder Back cancel (x, alpha): release=($releasedX, $releasedAlpha), frames=$frames"
        println(trace)
        val events = ShadowLog.getLogsForTag("FragmentManager").drop(firstEvent)
        println("Folder cancel callbacks=$cancelled, sameView=${visible === folders.view}, " +
            "visible=${visible.isVisibleInWindow()}, resumed=${folders.isResumed}, depth=${fragments.backStackEntryCount}")
        events.forEach { println("FragmentManager ${it.msg}") }
        assertEquals("FragmentManager must acknowledge the cancelled pop", 1, cancelled)
        assertTrue(trace, frames.any { (x, alpha) -> x > 0f && x < releasedX && alpha > releasedAlpha && alpha < 1f })
        val rest = 0f to 1f
        val firstRest = frames.indexOf(rest)
        assertTrue(trace, firstRest in 0 until frames.lastIndex && frames.drop(firstRest).all { it == rest })
        assertSame(folders, section("folders"))
        assertEquals(1, fragments.backStackEntryCount)
        assertTrue(overview.isHidden)
        assertSame(visible, folders.requireView())
        assertEquals(folderTitle, activity.title)
        assertNoWritesOrReload()
        assertEquals(0f, visible.translationX)
        assertEquals(1f, visible.alpha)
        seek()
        dispatcher.onBackPressed()
        looper.idleFor(Duration.ofMillis(350))
        assertSame(overview, section("main"))
        await { menu.findItem(R.id.delete_account)?.isVisible == true }
        assertEquals(overview.preferenceScreen.title, activity.title)
        assertNoWritesOrReload()
        assertSame(list, overview.listView)
        assertEquals(initialFirst, manager.findFirstVisibleItemPosition())
        assertEquals(0, fragments.backStackEntryCount)
    }

    @Test
    @Config(sdk = [35], qualifiers = "ar-rEG-ldrtl-w360dp-h480dp")
    fun cancelledFolderBackKeepsBothReleasedLayersAndRetiresTheReturnOnTheNextGesture() {
        val overview = section("main")
        activity.showSettingsScreen(overview, "folders")
        val folders = section("folders")
        val visible = folders.requireView()
        val covered = overview.requireView()
        val container = visible.parent as ViewGroup
        val host = container.parent as FrameLayout
        val original = host.children.toSet()
        val dispatcher = activity.onBackPressedDispatcher
        val sampleX = host.width / 2
        val sampleY = host.height / 2
        // A single known pixel distinguishes the retained overview from the window backdrop.
        val marker = android.graphics.drawable.ColorDrawable(android.graphics.Color.GREEN).apply {
            setBounds(sampleX - 18, sampleY - 18, sampleX + 18, sampleY + 18)
        }
        covered.overlay.add(marker)
        val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        fun assertCoveredPixel() {
            pixel.eraseColor(android.graphics.Color.TRANSPARENT)
            val canvas = Canvas(pixel)
            canvas.translate(-sampleX.toFloat(), -sampleY.toFloat())
            host.draw(canvas)
            val color = pixel.getPixel(0, 0)
            // At 75% seek the XML gives the folder ~4% opacity over the green marker.
            assertTrue("Missing retained overview pixel: ${Integer.toHexString(color)}",
                android.graphics.Color.green(color) > 220 && android.graphics.Color.red(color) < 35)
        }
        var round = 0
        fun pose(view: View): String {
            val location = IntArray(2).also(view::getLocationInWindow)
            return "bounds=[${view.left},${view.top},${view.right},${view.bottom}] " +
                "at=${location.contentToString()} dir=${view.layoutDirection}/resolved=${view.isLayoutDirectionResolved} " +
                "x=${view.translationX} alpha=${view.alpha} visibility=${view.visibility}"
        }
        fun state(stage: String) = "RTL folder $stage round=$round container=${pose(container)} " +
            "folder=${pose(visible)} overview=${pose(covered)} resumed=${folders.isResumed} " +
            "hidden=${overview.isHidden} layers=${host.childCount} depth=${fragments.backStackEntryCount}"
        fun capture(stage: String) {
            if (round != 1) return
            val dir = System.getenv("MAIL_ACCOUNT_CAPTURE_DIR")?.let(::File) ?: return
            val window = activity.window.decorView
            val image = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888)
            try {
                // Keep the diagnostic pixel in its own assertions and the actual UI in every PNG.
                marker.alpha = 0
                window.draw(Canvas(image))
                dir.mkdirs()
                File(dir, "folder-rtl-$stage.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                marker.alpha = 255
                image.recycle()
            }
        }
        fragments.addOnBackStackChangedListener(object : FragmentManager.OnBackStackChangedListener {
            override fun onBackStackChanged() = Unit
            override fun onBackStackChangeProgressed(backEvent: BackEventCompat) {
                if (round == 1) println(state("progress-callback"))
            }
        })
        fun event(progress: Float) = BackEventCompat(host.width.toFloat(), 20f, progress, BackEventCompat.EDGE_RIGHT)
        fun seek() {
            round++
            capture("before")
            if (round == 1) println(state("before"))
            dispatcher.dispatchOnBackStarted(event(0f))
            advancePausedFrames(32)
            dispatcher.dispatchOnBackProgressed(event(.75f))
            advancePausedFrames(16)
            assertTrue(visible.translationX < 0f)
            assertCoveredPixel()
            capture("release")
        }
        fun cancel(): View {
            val folderX = visible.translationX
            val folderAlpha = visible.alpha
            val overviewX = covered.translationX
            val overviewAlpha = covered.alpha
            if (round == 1) println(state("release"))
            dispatcher.dispatchOnBackCancelled()
            val after = state("cancel-callback")
            if (round == 1) println(after)
            val added = host.children.filter { it !in original }.toList()
            assertEquals(after, 1, added.size)
            val preview = added.single()
            assertEquals(folderX, visible.translationX)
            assertEquals(folderAlpha, visible.alpha)
            assertEquals(overviewX, preview.translationX)
            assertEquals(overviewAlpha, preview.alpha)
            assertFalse(preview.isClickable || preview.isFocusable)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, preview.importantForAccessibility)
            assertTrue(overview.isHidden && !overview.isResumed && folders.isResumed)
            advancePausedFrames(16)
            assertCoveredPixel()
            capture("first-return")
            advancePausedFrames(32)
            assertTrue(visible.alpha > folderAlpha && visible.alpha < 1f)
            capture("mid-return")
            return preview
        }
        try {
            seek()
            val complete = cancel()
            advancePausedFrames(activity.resources.getInteger(R.integer.email_route_duration).toLong())
            assertFalse(complete.isAttachedToWindow)
            assertEquals(0f, kotlin.math.abs(visible.translationX))
            assertEquals(1f, visible.alpha)
            assertSame(folders, section("folders"))
            capture("rest")
            seek()
            val first = cancel()
            seek()
            assertFalse(first.isAttachedToWindow)
            val second = cancel()
            assertNotSame(first, second)
            seek()
            assertFalse(second.isAttachedToWindow)
            dispatcher.onBackPressed()
            assertSame(overview, section("main"))
            advancePausedFrames(350)
            assertEquals(original, host.children.toSet())
            assertEquals(0, fragments.backStackEntryCount)
            assertEquals(0f, covered.translationX)
            assertEquals(1f, covered.alpha)
        } finally {
            covered.overlay.remove(marker)
            pixel.recycle()
        }
    }

    @Test
    @Config(sdk = [35])
    fun changedFolderBoundsRetireOnlyTheStillCurrentBackPresentation() {
        activity.showSettingsScreen(section("main"), "folders")
        val original = section("folders")
        val visible = original.requireView()
        val container = visible.parent as ViewGroup
        val host = container.parent as FrameLayout
        val layers = host.children.toSet()
        val oldDispatcher = activity.onBackPressedDispatcher
        val rest = visible.translationX to visible.alpha
        fun event(progress: Float) = BackEventCompat(0f, 20f, progress, BackEventCompat.EDGE_LEFT)
        fun seekOld() {
            oldDispatcher.dispatchOnBackStarted(event(0f))
            advancePausedFrames(32)
            oldDispatcher.dispatchOnBackProgressed(event(.75f))
            advancePausedFrames(16)
            assertTrue(visible.alpha < .1f)
        }
        fun cancelAfterChange() {
            oldDispatcher.dispatchOnBackCancelled()
            assertEquals(rest, visible.translationX to visible.alpha)
            assertEquals(layers, host.children.toSet())
            advancePausedFrames(32)
            assertEquals(rest, visible.translationX to visible.alpha)
            assertSame(original, section("folders"))
            assertEquals(1, fragments.backStackEntryCount)
        }

        // Origin only: both child sizes still match the unchanged container size.
        seekOld()
        container.offsetLeftAndRight(7)
        cancelAfterChange()
        container.offsetLeftAndRight(-7)

        seekOld()
        val originalRight = container.right
        container.layout(container.left, container.top, originalRight - 12, container.bottom)
        cancelAfterChange()
        container.layout(container.left, container.top, originalRight, container.bottom)

        // Replace the Activity during a seek. A late terminal from that dispatcher must leave
        // a newer folder's deliberate in-progress transform and its back-stack entry alone.
        seekOld()
        container.offsetTopAndBottom(5)
        replaceSettingsActivity()
        activity.showSettingsScreen(section("main"), "folders")
        val replacement = section("folders")
        assertNotSame(original, replacement)
        val newDispatcher = activity.onBackPressedDispatcher
        newDispatcher.dispatchOnBackStarted(event(0f))
        advancePausedFrames(32)
        newDispatcher.dispatchOnBackProgressed(event(.5f))
        advancePausedFrames(16)
        val newView = replacement.requireView()
        val posed = newView.translationX to newView.alpha
        assertTrue(posed.first > 0f && posed.second > 0f && posed.second < 1f)
        oldDispatcher.dispatchOnBackCancelled()
        advancePausedFrames(32)
        assertEquals(posed, newView.translationX to newView.alpha)
        assertEquals(1, fragments.backStackEntryCount)
        newDispatcher.onBackPressed()
        section("main")
        assertEquals(0, fragments.backStackEntryCount)
    }

    @Test
    fun popRestoresTheSameListPositionWithCurrentSummariesTitleAndMenu() {
        val root = section("main")
        val list = root.listView
        val adapter = requireNotNull(list.adapter)
        val layout = list.layoutManager as LinearLayoutManager
        val link = (adapter as PreferencePositionCallback).getPreferenceAdapterPosition("folders")
        layout.scrollToPositionWithOffset(link, 0)
        await { list.findViewHolderForAdapterPosition(link) != null && !list.isLayoutRequested }
        val position = layout.findFirstVisibleItemPosition()
        val top = requireNotNull(layout.findViewByPosition(position)).top

        var titleAtChildStart: CharSequence? = null
        val callbacks = object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentStarted(fm: FragmentManager, f: Fragment) {
                if (f is AccountSettingsFragment && f.preferenceScreen.key == "folders") {
                    titleAtChildStart = activity.title
                }
            }
        }
        fragments.registerFragmentLifecycleCallbacks(callbacks, false)
        activity.showSettingsScreen(root, "folders")
        activity.showSettingsScreen(root, "folders")
        val child = section("folders")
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
        activity.showSettingsScreen(first, "folders")
        section("folders")
        restoreActivityFromSavedState()

        val child = section("folders")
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

    private fun installTestCryptoProvider(): String {
        val provider = "test.example.pgp"
        val resolved = ResolveInfo().apply {
            serviceInfo = ServiceInfo().apply {
                packageName = provider
                name = "$provider.Service"
                applicationInfo = ApplicationInfo().apply { packageName = provider }
                nonLocalizedLabel = "Test key provider"
            }
        }
        val query = Intent(OpenPgpApi.SERVICE_INTENT_2).setPackage(provider)
        shadowOf(activity.packageManager).addResolveInfoForIntent(query, resolved)
        loadKoinModules(module {
            factory<OpenPgpApiManager> { mock {
                on { openPgpProviderState } doReturn OpenPgpApiManager.OpenPgpProviderState.OK
            } }
        })
        return provider
    }

    private fun restoreActivityFromSavedState() {
        val state = Bundle()
        requireNotNull(controller).pause().stop().saveInstanceState(state).destroy()
        controller = Robolectric.buildActivity(AccountSettingsActivity::class.java, launch)
        requireNotNull(controller).create(state).start().restoreInstanceState(state).postCreate(state)
            .resume().postResume().visible()
        focusSettingsWindow()
    }

    @Test
    @Config(sdk = [35])
    fun restoredLegacyFolderEntryDefersOverviewEffectsUntilBackCommits() {
        val first = section("main")
        val provider = installTestCryptoProvider()
        val query = Intent(OpenPgpApi.SERVICE_INTENT_2).setPackage(provider)
        fun notifications() = shadowOf(requireNotNull(activity.getSystemService(android.app.NotificationManager::class.java)))
        notifications().setNotificationsEnabled(true)
        accounts.updateSync(account.id) {
            it.copy(isNotifyNewMail = true, openPgpProvider = provider, openPgpKey = 42L,
                identities = listOf(Identity(name = "Fixture", email = "fixture@example.test")))
        }
        await { first.findPreference<TwoStatePreference>("openpgp_provider")?.isChecked == true }

        // The installed version saved both the lifecycle reversal and the old animation IDs in this record.
        val beforeRestore = ManageFoldersFragment().apply {
            arguments = Bundle().apply { putString(ManageFoldersFragment.EXTRA_ACCOUNT, account.id.toString()) }
        }
        fragments.beginTransaction()
            .setCustomAnimations(R.animator.email_route_forward, 0, R.animator.email_route_back, 0)
            .setReorderingAllowed(true)
            .hide(first)
            .setMaxLifecycle(first, Lifecycle.State.STARTED)
            .add(R.id.accountSettingsContainer, beforeRestore)
            .addToBackStack(null)
            .commit()
        assertSame(beforeRestore, section("folders"))
        restoreActivityFromSavedState()
        val folders = section("folders")
        val overview = fragments.fragments.filterIsInstance<AccountSettingsFragment>().single { it.preferenceScreen.key == "main" }
        assertNotSame(beforeRestore, folders)
        assertNotSame(first, overview)
        val list = overview.listView
        val crypto = requireNotNull(overview.findPreference<TwoStatePreference>("openpgp_provider"))
        val warning = requireNotNull(overview.findPreference<Preference>("system_notifications_disabled"))
        assertTrue(crypto.isChecked)
        assertFalse(warning.isVisible)
        val writes = accounts.savedAccounts.size
        val reads = catalogReads

        // The OS state changes while the overview is covered. The account itself emits no update.
        shadowOf(activity.packageManager).removeResolveInfosForIntent(query, provider)
        notifications().setNotificationsEnabled(false)
        val dispatcher = activity.onBackPressedDispatcher
        val looper = shadowOf(Looper.getMainLooper())
        looper.idleFor(Duration.ofMillis(350))
        var progressEvents = 0
        var committedPops = 0
        fragments.addOnBackStackChangedListener(object : FragmentManager.OnBackStackChangedListener {
            override fun onBackStackChanged() = Unit
            override fun onBackStackChangeProgressed(backEvent: BackEventCompat) {
                progressEvents++
            }
            override fun onBackStackChangeCommitted(fragment: Fragment, pop: Boolean) {
                if (pop && fragment === overview) committedPops++
            }
        })
        fun seek() {
            val before = progressEvents
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 20f, 0f, BackEventCompat.EDGE_LEFT))
            looper.idleFor(Duration.ofMillis(32))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(0f, 20f, .75f, BackEventCompat.EDGE_LEFT))
            looper.idleFor(Duration.ofMillis(32))
            assertTrue("FragmentManager did not seek the restored record", progressEvents > before)
            assertEquals(0, committedPops)
            assertEquals(folders.preferenceScreen.title, activity.title)
            assertEquals(null, menu.findItem(R.id.delete_account))
            assertTrue(crypto.isChecked)
            assertFalse(warning.isVisible)
            assertEquals(writes, accounts.savedAccounts.size)
            assertEquals(reads, catalogReads)
        }
        seek()
        dispatcher.dispatchOnBackCancelled()
        looper.idleFor(Duration.ofMillis(350))
        assertSame(folders, section("folders"))
        assertTrue(overview.isHidden)
        assertTrue(crypto.isChecked)
        assertFalse(warning.isVisible)
        assertEquals(1, fragments.backStackEntryCount)
        seek()
        dispatcher.onBackPressed()
        assertSame(overview, section("main"))
        await { menu.findItem(R.id.delete_account)?.isVisible == true && !crypto.isChecked && warning.isVisible }
        assertEquals(overview.preferenceScreen.title, activity.title)
        assertSame(list, overview.listView)
        assertEquals(0, fragments.backStackEntryCount)
        assertEquals(1, committedPops)
        assertEquals(writes, accounts.savedAccounts.size)
        assertEquals(reads, catalogReads)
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
        assertEquals(0, folderPosition(folders, "folder_list_status"))

        failFolderQuery(folders)

        val retry = requireNotNull(list.findViewHolderForAdapterPosition(0)?.itemView)
        assertEquals(list.paddingTop, retry.top)
        assertEquals(0, layout.findFirstCompletelyVisibleItemPosition())
        assertFalse(list.canScrollVertically(-1))
    }

    @Test
    @Config(qualifiers = "w360dp-h360dp")
    fun failedFolderLoadDoesNotJumpADeliberatelyScrolledListToRetry() {
        displayFolders = (1L..16L).map { DisplayFolder(Folder(it, "Folder $it", FolderType.REGULAR, false), false, 0, 0, "/") }
        val folders = openFolderLoading()
        val list = folders.listView
        val layout = list.layoutManager as LinearLayoutManager
        await { (list.adapter?.itemCount ?: 0) >= displayFolders.size }
        layout.scrollToPositionWithOffset(8, 0)
        await {
            !list.isLayoutRequested && list.canScrollVertically(-1) && layout.findFirstVisibleItemPosition() > 0
        }
        val prior = layout.findFirstVisibleItemPosition()
        val priorTop = requireNotNull(layout.findViewByPosition(prior)).top

        failFolderQuery(folders)

        assertTrue(list.canScrollVertically(-1))
        assertEquals(prior, layout.findFirstVisibleItemPosition())
        assertEquals(priorTop, requireNotNull(layout.findViewByPosition(prior)).top)
    }

    @Test
    fun failedChoiceRetryPreservesAccountAndReadsOnlyTheChoiceCatalog() {
        val folders = openFolderLoading()
        val saved = accounts.savedAccounts.size
        val original = accounts.findById(account.id)
        val title = activity.getString(R.string.special_folders_loading)
        assertEquals(1, visibleLabels(folders.listView).count { it.second == title })
        failFolderQuery(folders)
        val failed = activity.getString(R.string.folder_choices_unavailable)
        assertEquals(1, visibleLabels(folders.listView).count { it.second == failed })
        folderResult = CompletableDeferred()
        val status = requireNotNull(folders.findPreference<Preference>("folder_list_status"))
        assertTrue(folderActionRow(folders, status.key).performClick())
        await { catalogReads == 2 && status.title == title && !status.isSelectable }
        folderResult.complete(Outcome.Success(emptyList()))
        await { status.title == activity.getString(R.string.folder_list_empty) }
        assertEquals(1, displayReads)
        assertEquals(saved, accounts.savedAccounts.size)
        assertEquals(original, accounts.findById(account.id))
    }

    @Test
    fun failedDisplayRetryPreservesAvailableRoleChoicesAndReadsOnlyDisplayCatalog() {
        failDisplayRead = true
        folderResult.complete(Outcome.Success(emptyList()))
        activity.showSettingsScreen(section("main"), "folders")
        val folders = section("folders")
        val status = requireNotNull(folders.findPreference<Preference>("folder_list_status"))
        requireNotNull(folders.findPreference<Preference>("folder_assignments")).performClick()
        val archive = requireNotNull(folders.findPreference<ListPreference>("archive_folder"))
        await { status.isSelectable && status.title == activity.getString(R.string.folder_list_unavailable) && archive.isEnabled }
        failDisplayRead = false
        status.performClick()
        await { displayReads == 2 && status.title == activity.getString(R.string.folder_list_empty) && !status.isSelectable }
        assertEquals(1, catalogReads)
    }

    @Test
    fun filterShowsOnlyThePhysicalCatalogStatusAndRestoresFailedRoleChoicesOnClear() {
        displayFolders = listOf(DisplayFolder(Folder(21, "Deleted Items", FolderType.TRASH, false), false, 0, 0, "/"))
        val folders = openFolderLoading()
        failFolderQuery(folders)
        val status = requireNotNull(folders.findPreference<Preference>("folder_list_status"))
        val item = folderSearchItem(folders)
        assertTrue(item.expandActionView())
        val search = item.actionView as NativeSearchView
        search.setQuery("no match", false)
        await { status.title == activity.getString(R.string.folder_list_no_matches) && !status.isSelectable && status.isVisible }
        search.setQuery("Deleted", false)
        await { !status.isVisible }
        search.setQuery("", false)
        await { status.title == activity.getString(R.string.folder_choices_unavailable) && status.isSelectable && status.isVisible }
        assertEquals(1, catalogReads)
        assertEquals(1, displayReads)
    }

    private fun openPopulatedTrashFolder(catalog: List<RemoteFolder>, additionalPhysical: Int = 0): AccountSettingsFragment {
        displayFolders = listOf(DisplayFolder(Folder(21, "Deleted Items", FolderType.TRASH, false), false, 0, 0, "/")) +
            List(additionalPhysical) { i -> DisplayFolder(Folder(1000L + i, "Folder $i", FolderType.REGULAR, false), false, 0, 0, "/") }
        accounts.updateSync(account.id) { it.copy(trashFolderId = 21) }
        val folders = openFolderLoading()
        folderResult.complete(Outcome.Success(catalog))
        awaitPopulatedFolderWindow(folders, displayFolders.map { it.folder.id })
        return folders
    }

    @Test
    fun folderDisclosureReversesItsExitAndRetiresOnlyItsOwnedWheel() {
        val remote = RemoteFolder(21, "deleted", "Deleted Items", FolderType.TRASH)
        val folders = openPopulatedTrashFolder(listOf(remote), additionalPhysical = 256)
        val physical = (folders.listView.adapter as ConcatAdapter).adapters.last() as app.smallthings.email.legacy.ui.managefolders.FolderListAdapter
        val original = physical.currentList
        exerciseFolderReveal(folders, reverse = true)
        assertSame(original, physical.currentList)
        assertEquals(257, original.size)
        assertTrue(folders.listView.childCount < original.size)
        val field = requireNotNull(folders.findPreference<FolderListPreference>("archive_folder"))
        val role = requireNotNull(folders.findPreference<ReverbDropdownPreference>("folder_role_selector"))
        val stamp = requireNotNull(field.boundChoiceVersion)
        val writes = accounts.savedAccounts.size
        val popup = openPictureWheel(field, folders)
        assertTrue(popup.picker.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        // Simulate loss of editor admission while the real overlay owns focus (for example a new search).
        folders.showFolderRoles(false)
        await { !popup.pane.isAttachedToWindow && field.boundChoiceVersion == null && !field.isVisible }
        folders.showFolderRoles(true)
        await { field.boundChoiceVersion != null && field.boundChoiceVersion !== stamp && role.isVisible }
        requireNotNull(field.onBoundChoice).invoke(stamp, "MANUAL|21")
        assertEquals(writes, accounts.savedAccounts.size)
    }

    @Test
    fun zeroSystemScaleOpensAndClosesTheMeasuredFolderEditor() {
        val resolver = activity.contentResolver
        val key = android.provider.Settings.Global.ANIMATOR_DURATION_SCALE
        val before = android.provider.Settings.Global.getString(resolver, key)
        val scale = android.provider.Settings.Global.getFloat(resolver, key, 1f)
        val platform = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", java.lang.Float.TYPE)
        val previousPlatform = ValueAnimator::class.java.getDeclaredMethod("getDurationScale").invoke(null) as Float
        try {
            android.provider.Settings.Global.putFloat(resolver, key, 0f)
            platform.invoke(null, 0f)
            resolver.notifyChange(android.provider.Settings.Global.getUriFor(key), null)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0f, smallthingz.ui.interaction.view.readCachedAnimatorDurationScale(activity), 0f)
            val folders = openPopulatedTrashFolder(listOf(RemoteFolder(21, "deleted", "Deleted Items", FolderType.TRASH)))
            exerciseFolderReveal(folders, reduced = true)
        } finally {
            android.provider.Settings.Global.putFloat(resolver, key, scale)
            android.provider.Settings.Global.putString(resolver, key, before)
            platform.invoke(null, previousPlatform)
            resolver.notifyChange(android.provider.Settings.Global.getUriFor(key), null)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun roleWheelStagesAccessiblyAndRejectsRetiredDestinationAfterSwitchAndRefresh() {
        val catalog = listOf(RemoteFolder(21, "deleted", "Deleted Items", FolderType.TRASH))
        val folders = openPopulatedTrashFolder(catalog)
        val disclosure = requireNotNull(folders.findPreference<Preference>("folder_assignments"))
        val role = requireNotNull(folders.findPreference<app.smallthings.email.legacy.ui.settings.general.ReverbDropdownPreference>("folder_role_selector"))
        val archive = requireNotNull(folders.findPreference<FolderListPreference>("archive_folder"))
        val drafts = requireNotNull(folders.findPreference<FolderListPreference>("drafts_folder"))
        assertFalse(archive.isVisible)
        assertEquals(1f, activity.resources.configuration.fontScale, 0f)
        assertFalse(activity.reverbUiEnvironment().darkTheme)
        settleAccountWindow(activity.window.decorView)
        assertFolderRevealGeometry(folders)
        assertTrue(archive.isVisible && archive.isEnabled && folderPosition(folders, role.key) >= 0)
        val oldArchive = requireNotNull(archive.boundChoiceVersion)
        val writes = accounts.savedAccounts.size
        fun browseRole(key: Int) {
            val wheel = openPictureWheel(role, folders)
            assertTrue(wheel.picker.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
            await { wheel.rowAtAnchor()?.choiceLabel() == role.entries[1].toString() }
            assertEquals("archive_folder", role.value)
            assertEquals(writes, accounts.savedAccounts.size)
            assertTrue(wheel.pane.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)))
            assertTrue(wheel.pane.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key)))
            await { !wheel.pane.isAttachedToWindow }
        }
        browseRole(KeyEvent.KEYCODE_ESCAPE)
        assertTrue(archive.isVisible)
        browseRole(KeyEvent.KEYCODE_BACK)
        await { drafts.isVisible && drafts.isEnabled && !archive.isVisible && role.value == "drafts_folder" }
        requireNotNull(archive.onBoundChoice).invoke(oldArchive, "MANUAL|21")
        requireNotNull(drafts.onBoundChoice).invoke(oldArchive, "MANUAL|21")
        assertEquals(writes, accounts.savedAccounts.size)

        val oldDrafts = requireNotNull(drafts.boundChoiceVersion)
        folderResult = CompletableDeferred()
        accounts.updateSync(account.id) { it.copy(lastFolderListRefreshTime = it.lastFolderListRefreshTime + 1) }
        await { !drafts.isEnabled && drafts.boundChoiceVersion == null }
        folderResult.complete(Outcome.Success(catalog))
        await { drafts.isEnabled && drafts.boundChoiceVersion !== oldDrafts }
        val refreshedWrites = accounts.savedAccounts.size
        requireNotNull(drafts.onBoundChoice).invoke(oldDrafts, "MANUAL|21")
        assertEquals(refreshedWrites, accounts.savedAccounts.size)
        val destination = openPictureWheel(drafts, folders)
        val from = drafts.findIndexOfValue(drafts.value)
        val to = drafts.findIndexOfValue("MANUAL|21")
        assertTrue(from >= 0 && to > from)
        for (index in (from + 1)..to) {
            assertTrue(destination.picker.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
            await { destination.rowAtAnchor()?.choiceLabel() == drafts.entries[index].toString() }
        }
        assertEquals(refreshedWrites, accounts.savedAccounts.size)
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            assertTrue(destination.pane.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK)))
        }
        await { !destination.pane.isAttachedToWindow && accounts.findById(account.id)?.draftsFolderId == 21L }
        assertEquals(account.archiveFolderId, accounts.findById(account.id)?.archiveFolderId)
        activateFolderDisclosureWithKeyboard(folders)
        await {
            !role.isVisible && !drafts.isVisible && folderPosition(folders, role.key) < 0 &&
                (folders.listView.findFocus() as? SettingsActionRow)?.titleView?.text?.toString() == disclosure.title.toString()
        }
        activity.onBackPressedDispatcher.onBackPressed()
        activity.showSettingsScreen(section("main"), "folders")
        val reopened = section("folders")
        awaitPopulatedFolderWindow(reopened, listOf(21L))
        val row = folderActionRow(reopened, "folder_assignments")
        assertEquals(activity.getString(R.string.show_folder_assignments), row.titleView.text.toString())
        assertEquals(21L, accounts.findById(account.id)?.draftsFolderId)
    }

    @Test
    @Config(qualifiers = "ar-rEG-ldrtl-w320dp-h640dp-night")
    fun onePhysicalAliasCarriesItsRolesAndPreservesLocalRowsAtLargeText() {
        loadKoinModules(module {
            single<ThemeManager> { mock { on { appThemeResourceId } doReturn R.style.Theme_Email_Dark } }
        })
        replaceSettingsActivity()
        assertTrue(activity.reverbUiEnvironment().darkTheme)
        val resources = activity.resources
        val previous = Configuration(resources.configuration)
        try {
            resources.updateConfiguration(Configuration(previous).apply { fontScale = 2f }, resources.displayMetrics)
            displayFolders = listOf(
                DisplayFolder(Folder(21, "Deleted Items", FolderType.TRASH, false), false, 0, 0, "/"),
                DisplayFolder(Folder(22, "Local Outbox", FolderType.OUTBOX, true), false, 0, 0, "/"),
            )
            accounts.updateSync(account.id) {
                it.copy(trashFolderId = 21, archiveFolderId = 21, sentFolderId = 21, importedSentFolder = "Pending sent")
            }
            val folders = openFolderLoading()
            folderResult.complete(Outcome.Success(listOf(RemoteFolder(21, "deleted", "Deleted Items", FolderType.TRASH))))
            val adapter = (folders.listView.adapter as ConcatAdapter).adapters.last() as app.smallthings.email.legacy.ui.managefolders.FolderListAdapter
            await { adapter.currentList.size == 2 && adapter.currentList.first().roles.size == 2 }
            val alias = adapter.currentList.single { it.folderId == 21L }
            val archive = activity.getString(R.string.navigation_drawer_dropdown_unified_archive_title)
            val trash = activity.getString(R.string.special_mailbox_name_trash)
            assertEquals("Deleted Items", alias.displayName)
            assertEquals(listOf(archive, trash), alias.roles)
            assertEquals(FolderIconProvider().getFolderIcon(FolderType.TRASH), alias.folderIconResource)
            assertEquals(activity.getString(R.string.special_mailbox_name_outbox), adapter.currentList.last().displayName)
            assertTrue(adapter.currentList.last().roles.isEmpty())
            awaitPopulatedFolderWindow(folders, listOf(21L, 22L))
            val list = folders.listView
            val index = (list.adapter as ConcatAdapter).adapters.first().itemCount
            (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(index, 0)
            fun aliasRow() = (list.findViewHolderForAdapterPosition(index)?.itemView as? ViewGroup)?.descendants
                ?.filterIsInstance<smallthingz.ui.components.NativeSettingsRow>()?.singleOrNull()
            await { aliasRow()?.isShown == true }
            val row = requireNotNull(aliasRow())
            val info = requireNotNull(row.createAccessibilityNodeInfo())
            assertTrue(info.isFocusable && info.isClickable)
            val description = info.contentDescription.toString()
            assertTrue(listOf("Deleted Items", archive, trash).all { it in description })
            assertTrue(row.resources.configuration.fontScale >= 2f)
            assertEquals(View.LAYOUT_DIRECTION_RTL, row.layoutDirection)
            settleAccountWindow(activity.window.decorView)
            exerciseFolderReveal(folders, reopen = true)
            val selector = requireNotNull(folders.findPreference<ListPreference>("folder_role_selector"))
            val wheel = openPictureWheel(selector, folders)
            settleAccountWindow(activity.window.decorView)
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                assertTrue(wheel.pane.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_ESCAPE)))
            }
            await { !wheel.pane.isAttachedToWindow }
            settleAccountWindow(activity.window.decorView)
            assertFolderDestinationVisible(folders, alias.displayName)
            val item = folderSearchItem(folders)
            assertTrue(item.expandActionView())
            (item.actionView as NativeSearchView).setQuery(archive, false)
            await { adapter.currentList.size == 1 }
            assertEquals(21L, adapter.currentList.single().folderId)
        } finally {
            resources.updateConfiguration(previous, resources.displayMetrics)
        }
    }

    @Test
    fun renamedPhysicalFolderKeepsItsRoleSearchAndNavigationIdentity() {
        val physical = DisplayFolder(Folder(21, "Deleted Items", FolderType.TRASH, false), false, 0, 0, "/")
        displayFolders = listOf(physical)
        accounts.updateSync(account.id) { it.copy(trashFolderId = physical.folder.id) }
        val folders = openFolderLoading()
        val remote = RemoteFolder(21, "server-trash", "Deleted Items", FolderType.TRASH)
        folderResult.complete(Outcome.Success(listOf(remote)))
        val item = folderSearchItem(folders)
        assertTrue(item.expandActionView())
        (item.actionView as NativeSearchView).setQuery(activity.getString(R.string.special_mailbox_name_trash), false)
        val list = folders.listView
        val adapter = (list.adapter as ConcatAdapter).adapters.last() as app.smallthings.email.legacy.ui.managefolders.FolderListAdapter
        await { adapter.currentList.singleOrNull()?.displayName == "Deleted Items" }
        val previousId = adapter.getItemId(0)
        val renamed = "Retired Items"
        displayFolders = listOf(physical.copy(folder = physical.folder.copy(name = renamed)))
        await { adapter.currentList.singleOrNull()?.displayName == renamed }
        assertEquals(previousId, adapter.getItemId(0))
        fun renamedRow() = list.descendants.filterIsInstance<smallthingz.ui.components.NativeSettingsRow>()
            .singleOrNull { it.isShown && it.titleView.text.toString() == renamed }
        await { renamedRow() != null }
        assertTrue(requireNotNull(renamedRow()).performClick())
        val intent = requireNotNull(shadowOf(activity).nextStartedActivity)
        assertEquals(account.id.toString(), intent.getStringExtra("account"))
        assertEquals(21L, intent.getLongExtra("folderId", -1))
    }

    @Test
    fun accountWithoutMoveOrSubscriptionSupportKeepsOnlyAutoSelectAndPhysicalFolderNavigation() {
        moveCapable = false
        supportsSubscriptions = false
        val folders = openFolderLoading()
        val initial = requireNotNull(folders.findPreference<FolderListPreference>("auto_select_folder"))
        assertTrue(initial.isVisible)
        assertEquals(null, folders.findPreference<Preference>("subscribed_folders_only"))
        assertFalse(requireNotNull(folders.findPreference<Preference>("folder_assignments")).isVisible)
        assertFalse(requireNotNull(folders.findPreference<FolderListPreference>("archive_folder")).isVisible)
        val missing = requireNotNull(accounts.updateSync(account.id) { it.copy(importedAutoExpandFolder = "Deferred") })
        await { initial.summary == activity.getString(R.string.imported_auto_select_folder_pending) }
        folderResult.complete(Outcome.Success(emptyList()))
        await { initial.isEnabled }
        assertEquals(FolderListPreference.PENDING_IMPORTED_FOLDER_VALUE, initial.value)
        assertEquals(missing, accounts.findById(account.id))
    }

    private fun folderSearchItem(folders: AccountSettingsFragment): MenuItem {
        fun item() = menu.findItem(R.id.filter_folders)
        await("The resumed folder toolbar did not publish its search action") {
            folders.isResumed && activity.ownsSection(folders) &&
                item()?.let { it.isVisible && it.isEnabled && it.actionView is NativeSearchView } == true
        }
        return requireNotNull(item())
    }

    private fun fieldRoot(holder: RecyclerView.ViewHolder, field: ListPreference): ViewGroup? {
        val item = holder.itemView as? ViewGroup ?: return null
        if (field.parent !is FolderAssignmentsPreference) return item
        val expansion = item.findViewById<ViewGroup>(R.id.folder_assignment_expansion) ?: return null
        return expansion.descendants.filterIsInstance<app.smallthings.email.legacy.ui.settings.general.ReverbPreferenceContent>()
            .singleOrNull { it.isBoundTo(field) }
    }

    private fun folderActionRow(folders: AccountSettingsFragment, key: String): SettingsActionRow {
        val list = folders.listView
        fun position() = folderPosition(folders, key)
        await("Folder action '$key' was not inserted") { position() >= 0 && !list.hasPendingAdapterUpdates() }
        (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(position(), 0)
        fun row() = list.findViewHolderForAdapterPosition(position())?.itemView
            ?.findViewById<ViewGroup>(R.id.reverb_preference_content)?.descendants?.filterIsInstance<SettingsActionRow>()?.singleOrNull()
        await("Folder action '$key' was not ready for input") {
            row()?.let { it.isVisibleInWindow() && it.isFocusable && it.isClickable && it.isEnabled } == true &&
                !list.isLayoutRequested && !list.isAnimating && !list.hasPendingAdapterUpdates()
        }
        return requireNotNull(row())
    }

    private fun activateFolderDisclosureWithKeyboard(folders: AccountSettingsFragment) {
        val row = folderActionRow(folders, "folder_assignments")
        assertTrue(row.requestFocusFromTouch())
        assertTrue(row.hasFocus())
        pressFolderDisclosureEnter(row)
    }

    private fun pressFolderDisclosureEnter(row: SettingsActionRow) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            assertTrue(row.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_ENTER)))
        }
    }

    private fun exerciseFolderReveal(
        folders: AccountSettingsFragment,
        reverse: Boolean = false,
        reduced: Boolean = false,
        reopen: Boolean = false,
    ) {
        val list = folders.listView
        val prefs = (list.adapter as ConcatAdapter).adapters.first()
        val action = folderActionRow(folders, "folder_assignments")
        assertTrue(action.requestFocusFromTouch())
        val holder = requireNotNull(list.findViewHolderForAdapterPosition(folderPosition(folders, "folder_assignments")))
        val reveal = (holder.itemView as ViewGroup).descendants.filterIsInstance<NativeExpansionView>().single()
        val conflicts = mutableListOf<String>()
        val initialCount = prefs.itemCount
        val heights = mutableListOf<Int>()
        val frames = if (reduced) 6 else 48
        fun sample(phase: String, count: Int) {
            heights.clear()
            repeat(count) { i ->
                advancePausedFrames(16)
                val body = reveal.content?.view
                val physical = list.findViewHolderForAdapterPosition(prefs.itemCount)?.itemView
                val occupied = reveal.height
                if (body is ViewGroup && occupied in 1 until body.height) {
                    heights += occupied
                    if (phase == "open" || phase == "reopen" || phase == "reverse") {
                        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, body.importantForAccessibility)
                        val hiddenField = body.descendants.filterIsInstance<NativeDropdown<*>>().last()
                        hiddenField.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)
                        assertFalse(hiddenField.performClick())
                        assertFalse(hiddenField.requestFocus())
                        assertFalse(requireNotNull((holder as PreferenceViewHolder).reverbDropdownOwner()).isExpanded)
                    }
                }
                if (body != null && physical != null && body.alpha > 0f) {
                    val clipped = Rect(reveal.screenBounds())
                    if (clipped.intersect(body.screenBounds()) && clipped.intersect(physical.screenBounds())) {
                        conflicts += "$phase/${i + 1}:$clipped"
                    }
                }
            }
            assertEquals(initialCount, prefs.itemCount)
            assertTrue("Clipped reveal crossed a physical row: $conflicts", conflicts.isEmpty())
            if (reduced) assertTrue("System scale zero showed intermediate heights: $heights", heights.isEmpty())
            else assertTrue("No measured movement in $phase: $heights", heights.distinct().size >= 2)
        }

        pressFolderDisclosureEnter(action)
        sample("open", frames)
        val body = requireNotNull(reveal.content?.view)
        assertEquals(body.height, reveal.height)
        assertEquals(1f, body.alpha, 0f)
        val controls = (body as ViewGroup).descendants.filterIsInstance<NativeDropdown<*>>().toList()
        assertEquals(2, controls.size)
        pressFolderDisclosureEnter(action)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, body.importantForAccessibility)
        assertTrue(controls.none { it.performClick() || it.isFocusable })
        if (reverse) {
            sample("interrupted-exit", 8)
            assertTrue(reveal.height in 1 until body.height)
            pressFolderDisclosureEnter(action)
            sample("reverse", frames)
            assertEquals(body.height, reveal.height)
            assertEquals(1f, body.alpha, 0f)
            assertSame(body, reveal.content?.view)
        } else {
            sample("close", frames)
            assertEquals(0, reveal.height)
            assertEquals(null, reveal.content)
            assertTrue(action.hasFocus())
            if (reopen) {
                pressFolderDisclosureEnter(action)
                sample("reopen", frames)
                assertEquals(requireNotNull(reveal.content).view.height, reveal.height)
            }
        }
    }

    private fun assertFolderRevealGeometry(folders: AccountSettingsFragment) {
        val list = folders.listView
        val row = folderActionRow(folders, "folder_assignments")
        assertTrue(row.requestFocusFromTouch())
        assertTrue(row.hasFocus())
        val adapters = (list.adapter as ConcatAdapter).adapters
        val prefs = adapters.first()
        val physical = adapters.last() as app.smallthings.email.legacy.ui.managefolders.FolderListAdapter
        val partialHeights = mutableSetOf<Int>()
        val intersections = mutableListOf<String>()
        fun sample(phase: String) {
            val host = list.findViewHolderForAdapterPosition(folderPosition(folders, "folder_assignments"))
            val reveal = (host?.itemView as? ViewGroup)?.descendants?.filterIsInstance<NativeExpansionView>()?.singleOrNull()
            val body = reveal?.content?.view
            val folder = list.findViewHolderForAdapterPosition(prefs.itemCount)?.itemView
            if (body != null && reveal != null && folder != null) {
                val boundary = reveal.screenBounds()
                val physicalBounds = folder.screenBounds()
                if (body.alpha > 0f && reveal.height in 1 until body.height) partialHeights.add(reveal.height)
                val occupied = Rect(boundary)
                val overlaps = body.alpha > 0f && occupied.intersect(body.screenBounds()) && occupied.intersect(physicalBounds)
                if (overlaps) intersections += "$phase=$occupied"
            }
        }

        sample("before")
        pressFolderDisclosureEnter(row)
        sample("input")
        repeat(48) { index ->
            advancePausedFrames(16)
            sample("frame-${index + 1}")
        }

        fun mounted(position: Int): View = requireNotNull(list.findViewHolderForAdapterPosition(position)).itemView
        val header = requireNotNull(list.findViewHolderForAdapterPosition(folderPosition(folders, "folder_assignments")))
        val roleChoice = requireNotNull(folders.findPreference<ListPreference>("folder_role_selector"))
        val destinationChoice = requireNotNull(folders.findPreference<ListPreference>("archive_folder"))
        val role = requireNotNull(fieldRoot(header, roleChoice))
        val destination = requireNotNull(fieldRoot(header, destinationChoice))
        assertTrue("No measured partial expansion: $partialHeights", partialHeights.size >= 2)
        assertTrue("Expansion crossed a folder: $intersections", intersections.isEmpty())
        assertEquals(listOf(21L), physical.currentList.map { it.folderId })
        val physicalRow = mounted(prefs.itemCount)
        assertFalse("Disclosure did not settle", list.itemAnimator?.isRunning == true)
        assertFalse(list.hasPendingAdapterUpdates() || list.isLayoutRequested)
        for (view in listOf(role, destination, physicalRow)) {
            assertTrue(view.isVisibleInWindow())
            assertEquals(0f, view.translationY, 0f)
            assertEquals(1f, view.alpha, 0f)
        }
        assertTrue(role.screenBounds().bottom <= destination.screenBounds().top)
        assertTrue(destination.screenBounds().bottom <= physicalRow.screenBounds().top)
        assertTrue(visibleLabels(role).map { it.second }.containsAll(listOf(roleChoice.title.toString(), roleChoice.entry.toString())))
        assertTrue(visibleLabels(destination).map { it.second }.containsAll(listOf(destinationChoice.title.toString(), destinationChoice.summary.toString())))
        assertTrue(visibleLabels(physicalRow).any { it.second == "Deleted Items" })
    }

    private fun assertFolderDestinationVisible(folders: AccountSettingsFragment, provider: String) {
        val field = requireNotNull(folders.findPreference<FolderListPreference>("archive_folder"))
        val holder = requireNotNull(folders.listView.findViewHolderForAdapterPosition(folderPosition(folders, field.key)))
        val label = requireNotNull(fieldRoot(holder, field)).descendants.filterIsInstance<ParagraphView>()
            .single { it.getText() == field.summary.toString() }
        val raw = label.getText()
        assertTrue(provider in raw && label.isVisibleInWindow())
    }

    private fun awaitPopulatedFolderWindow(folders: AccountSettingsFragment, expectedIds: List<Long>) {
        val list = folders.listView
        val physical = (list.adapter as ConcatAdapter).adapters.last() as app.smallthings.email.legacy.ui.managefolders.FolderListAdapter
        val status = requireNotNull(folders.findPreference<Preference>("folder_list_status"))
        val initial = requireNotNull(folders.findPreference<FolderListPreference>("auto_select_folder"))
        val loading = activity.getString(R.string.special_folders_loading)
        fun diagnostics() = "listState=${folders.folderListStatus}, autoEnabled=${initial.isEnabled}, " +
            "statusVisible=${status.isVisible}, position=${folderPosition(folders, status.key)}, " +
            "folders=${physical.currentList.size}, animating=${list.isAnimating}, pending=${list.hasPendingAdapterUpdates()}, " +
            "visibleLoading=${visibleLabels(list).count { it.second == loading }}"
        await("Both catalogs did not enter the populated model state", ::diagnostics) {
            physical.currentList.map { it.folderId } == expectedIds && folders.folderListStatus == FolderCatalogStatus.Ready &&
                initial.isEnabled && !status.isVisible
        }
        await("The populated folder window still showed its loading row", ::diagnostics) {
            folderPosition(folders, status.key) < 0 && !list.isLayoutRequested && !list.hasPendingAdapterUpdates() &&
                !list.isAnimating && visibleLabels(list).none { it.second == loading }
        }
    }

    private fun openFolderLoading(): AccountSettingsFragment {
        activity.showSettingsScreen(section("main"), "folders")
        val folders = section("folders")
        val title = activity.getString(R.string.special_folders_loading)
        val status = requireNotNull(folders.findPreference<Preference>("folder_list_status"))
        await {
            !folders.listView.isLayoutRequested && status.title == title && status.isVisible && !status.isSelectable &&
                folders.findPreference<ListPreference>("auto_select_folder")?.isEnabled == false
        }
        return folders
    }

    private fun failFolderQuery(folders: AccountSettingsFragment) {
        check(folderResult.complete(Outcome.Failure(FolderError.Unavailable)))
        val status = requireNotNull(folders.findPreference<Preference>("folder_list_status"))
        val title = activity.getString(R.string.folder_choices_unavailable)
        await {
            folderPosition(folders, "folder_list_status") == 0 &&
                !folders.listView.isLayoutRequested && !folders.listView.isAnimating &&
                status.title == title && status.isSelectable
        }
    }

    private fun folderPosition(folders: AccountSettingsFragment, key: String): Int {
        val pref = folders.findPreference<Preference>(key) ?: return RecyclerView.NO_POSITION
        if (!pref.isVisible) return RecyclerView.NO_POSITION
        val displayed = (pref.parent as? FolderAssignmentsPreference)?.key ?: key
        return ((folders.listView.adapter as ConcatAdapter).adapters.first() as PreferencePositionCallback)
            .getPreferenceAdapterPosition(displayed)
    }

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
