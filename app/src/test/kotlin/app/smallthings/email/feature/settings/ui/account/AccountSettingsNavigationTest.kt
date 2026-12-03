package app.smallthings.email.legacy.ui.settings.account

import androidx.preference.Preference
import androidx.preference.TwoStatePreference
import androidx.recyclerview.widget.ConcatAdapter
import app.smallthings.email.compat.legacy.ui.folder.DisplayFolderRepository
import app.smallthings.email.compat.legacy.ui.folder.FolderIconProvider
import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase.PollingReconciliation
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsOptionsMapper
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsViewModel
import app.smallthings.email.legacy.ui.managefolders.ManageFoldersViewModel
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
import android.view.KeyEvent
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
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType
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
                    on { getDisplayFoldersFlow(account.id, true) } doReturn flowOf(emptyList())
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
    @Config(qualifiers = "ar-rEG-ldrtl-w360dp-h640dp")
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
            if (large) resources.updateConfiguration(Configuration(previous).apply { fontScale = 1.7f }, resources.displayMetrics)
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

    private fun captureAccountFrame(name: String, view: View) {
        val dir = System.getenv("MAIL_ACCOUNT_CAPTURE_DIR")?.let(::File) ?: return
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
        var settled = 0
        await {
            val ready = view.isLaidOut && !view.isLayoutRequested
            settled = if (ready) settled + 1 else 0
            settled >= 3
        }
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
    fun folderRoleCandidatesFollowCatalogRefreshAndExternalRoleChanges() {
        val screen = openFolderLoading()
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
        val state = Bundle()
        requireNotNull(controller).pause().stop().saveInstanceState(state).destroy()
        controller = Robolectric.buildActivity(AccountSettingsActivity::class.java, launch)
        requireNotNull(controller).create(state).start().restoreInstanceState(state).postCreate(state)
            .resume().postResume().visible()
        focusSettingsWindow()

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
        ((folders.listView.adapter as ConcatAdapter).adapters.first() as PreferencePositionCallback)
            .getPreferenceAdapterPosition(key)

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
