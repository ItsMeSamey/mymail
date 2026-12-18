package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.legacy.ui.messagelist.item.inboxRowProjection
import app.smallthings.email.legacy.ui.messagelist.item.inboxRowFlags
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import app.smallthings.email.core.ui.theme.api.nativePageBackground
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.DrawableImageViewTarget
import java.time.Duration
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowPausedLooper
import androidx.recyclerview.widget.LinearLayoutManager
import app.smallthings.email.compat.ui.utils.linearlayoutmanager.LinearLayoutManager.SavedState as LegacyInboxPosition
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.android.testing.advancePausedFrames
import app.smallthings.email.feature.notification.api.content.AuthenticationErrorNotification
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.receiver.InAppNotificationStream
import app.smallthings.email.legacy.controller.HomeMailSynchronizer
import app.smallthings.email.legacy.controller.InboxSyncStatus
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.core.mailstore.folder.FakeOutboxFolderManager
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull as isNullArgument
import org.mockito.kotlin.times
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import app.smallthings.email.feature.mail.message.list.preferences.MessageListTypography
import app.smallthings.email.feature.mail.message.list.ui.component.organism.NativeMessageItemView
import app.smallthings.email.feature.mail.message.list.ui.state.Avatar
import app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi
import org.smallthingz.ui.NativeInboxRow
import android.content.res.Configuration
import android.graphics.Rect
import android.text.Spanned
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.AbsoluteSizeSpan
import android.view.MotionEvent
import app.smallthings.email.legacy.ui.messagelist.item.NativeMessageViewHolder
import android.view.accessibility.AccessibilityNodeInfo
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import assertk.Assert
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import assertk.assertions.isTrue
import assertk.assertions.support.expected
import app.smallthings.email.legacy.FontSizes
import app.smallthings.email.legacy.FontSizes.Companion.FONT_DEFAULT
import app.smallthings.email.legacy.FontSizes.Companion.LARGE
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.android.R
import app.smallthings.email.android.R as ThemeR
import android.widget.TextView
import app.smallthings.email.legacy.contacts.prepareAvatarGrain
import app.smallthings.email.legacy.contacts.ContactImage
import app.smallthings.email.legacy.contacts.ContactImageBitmapDecoderFactory
import app.smallthings.email.legacy.contacts.ContactLetterBitmapCreator
import app.smallthings.email.legacy.contacts.ContactLetterExtractor
import app.smallthings.email.legacy.contacts.ContactPhotoLoader
import app.smallthings.email.legacy.contacts.ContactPictureLoader
import app.smallthings.email.android.R as MessageListR
import kotlin.time.ExperimentalTime
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.testing.RobolectricTest
import androidx.recyclerview.widget.ItemTouchHelper
import app.smallthings.email.core.common.action.SwipeAction
import app.smallthings.email.core.common.action.SwipeActions
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListDateTimeFormat
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.core.preference.display.DisplaySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.verifyNoInteractions
import org.robolectric.Robolectric
import org.robolectric.util.ReflectionHelpers

private val SOME_ACCOUNT_ID = AccountIdFactory.of("6b84207b-25de-4dab-97c3-953bbf03fec6")
private const val FIRST_LINE_DEFAULT_FONT_SIZE = 16f
private const val SECOND_LINE_DEFAULT_FONT_SIZE = 14f
private const val DATE_DEFAULT_FONT_SIZE = 14f

private val DATE_TIME_FORMAT = MessageListDateTimeFormat.Contextual

class MessageListAdapterTest : RobolectricTest() {
    private val activityController = Robolectric.buildActivity(AppCompatActivity::class.java).create()
    val activity = activityController.get()
    val context: Context = ContextThemeWrapper(activity, R.style.Theme_Legacy_Test)

    val contactImage: ContactImage = mock()
    val contactsPictureLoader: ContactPictureLoader = mock {
        on { contactImageModel(any()) } doReturn contactImage
    }
    val listItemListener: MessageListItemActionListener = mock()

    @Test
    fun savedScrollSurvivesFooterOnlyLayoutWhileMailboxDataIsPending() {
        fun list(adapter: MessageListAdapter) = RecyclerView(context).apply {
            id = R.id.message_list
            layoutManager = MessageListLayoutManager(context)
            itemAnimator = null
            this.adapter = adapter
        }
        fun RecyclerView.layoutViewport() {
            val exact = View.MeasureSpec.EXACTLY
            measure(View.MeasureSpec.makeMeasureSpec(320, exact), View.MeasureSpec.makeMeasureSpec(280, exact))
            layout(0, 0, 320, 280)
        }
        val account = createLegacyAccount()
        val rows = (1L..35L).map { id ->
            createMessageListItem(account = account, uniqueId = id, messageUid = id.toString())
        }
        val original = createAdapter(showContactPicture = false)
        runBlocking { original.submitMessages(rows, Dispatchers.Unconfined) }
        val first = list(original)
        first.layoutViewport()
        (first.layoutManager as MessageListLayoutManager).scrollToPositionWithOffset(17, -6)
        first.layoutViewport()
        val saved = android.util.SparseArray<android.os.Parcelable>()
        first.saveHierarchyState(saved)

        val restored = createAdapter(showContactPicture = false)
        val second = list(restored)
        second.restoreHierarchyState(saved)
        restored.updateFooter("Loading")
        runBlocking { restored.submitMessages(emptyList(), Dispatchers.Unconfined, hasUnsyncedFolders = true) }
        second.layoutViewport()
        runBlocking { restored.submitMessages(rows, Dispatchers.Unconfined) }
        second.layoutViewport()
        val layout = second.layoutManager as MessageListLayoutManager
        assertEquals(17, layout.findFirstVisibleItemPosition())
        assertEquals(-6, layout.getDecoratedTop(checkNotNull(layout.findViewByPosition(17))))
    }

    @Test
    fun prependPinsOnlyAtTheStartAndRespectsLegacyAndExplicitOffsets() = runBlocking {
        val account = createLegacyAccount()
        val rows = (1L..35L).map { id ->
            createMessageListItem(account = account, uniqueId = id, messageUid = id.toString())
        }
        val mailbox = createAdapter(showContactPicture = false)
        val manager = MessageListLayoutManager(context)
        val list = RecyclerView(context).apply {
            layoutManager = manager
            itemAnimator = null
            adapter = mailbox
        }
        fun layoutAt(position: Int, offset: Int) {
            val exact = View.MeasureSpec.EXACTLY
            list.measure(View.MeasureSpec.makeMeasureSpec(320, exact), View.MeasureSpec.makeMeasureSpec(280, exact))
            list.layout(0, 0, 320, 280)
            assertEquals(position, manager.findFirstVisibleItemPosition())
            assertEquals(offset, manager.getDecoratedTop(checkNotNull(manager.findViewByPosition(position))))
        }
        mailbox.submitMessages(rows.drop(2), Dispatchers.Unconfined)
        layoutAt(0, 0)
        mailbox.submitMessages(rows.drop(1), Dispatchers.Unconfined)
        layoutAt(0, 0)

        val parcel = android.os.Parcel.obtain()
        try {
            parcel.writeString("app.smallthings.email.compat.ui.utils.linearlayoutmanager.LinearLayoutManager\$SavedState")
            parcel.writeInt(12)
            parcel.writeInt(-5)
            parcel.writeInt(0)
            parcel.setDataPosition(0)
            @Suppress("DEPRECATION")
            val saved = checkNotNull(parcel.readParcelable<LegacyInboxPosition>(LegacyInboxPosition::class.java.classLoader))
            manager.onRestoreInstanceState(saved)
            assertSame(saved, manager.onSaveInstanceState())
            layoutAt(12, -5)
        } finally {
            parcel.recycle()
        }
        mailbox.submitMessages(rows, Dispatchers.Unconfined)
        layoutAt(13, -5)
        manager.scrollToPositionWithOffset(0, 0)
        layoutAt(0, 0)
        manager.scrollToPositionWithOffset(7, -4)
        layoutAt(7, -4)
    }

    @Test
    fun firstCompletedEmptyMailboxReleasesTheAnchorEvenWithOnlyABanner() = runBlocking {
        val adapter = createAdapter()
        val banner = listOf(MessageListViewItem.InAppNotificationBannerList)
        adapter.submitMessages(banner, Dispatchers.Unconfined, hasUnsyncedFolders = true)
        assertEquals(RecyclerView.Adapter.StateRestorationPolicy.PREVENT, adapter.stateRestorationPolicy)
        adapter.submitMessages(banner, Dispatchers.Unconfined)
        assertEquals(RecyclerView.Adapter.StateRestorationPolicy.ALLOW, adapter.stateRestorationPolicy)
    }

    @Test
    @LooperMode(LooperMode.Mode.PAUSED)
    fun animatedPrependAndPendingNativeRestoreUseSeparateAnchors() = runBlocking {
        val account = createLegacyAccount()
        val rows = (1L..35L).map { id ->
            createMessageListItem(account = account, uniqueId = id, messageUid = id.toString())
        }
        val mailbox = createAdapter(showContactPicture = false)
        val manager = MessageListLayoutManager(context)
        val animator = MessageListItemAnimator()
        val list = RecyclerView(context).apply {
            adapter = mailbox
            layoutManager = manager
            itemAnimator = animator
            setPadding(0, 8, 0, 0)
        }
        fun layoutAt(position: Int, offset: Int) {
            val exact = View.MeasureSpec.EXACTLY
            list.measure(View.MeasureSpec.makeMeasureSpec(320, exact), View.MeasureSpec.makeMeasureSpec(280, exact))
            list.layout(0, 0, 320, 280)
            assertEquals(position, manager.findFirstVisibleItemPosition())
            assertEquals(list.paddingTop + offset, manager.getDecoratedTop(checkNotNull(manager.findViewByPosition(position))))
            animator.endAnimations()
        }
        mailbox.submitMessages(rows.drop(2), Dispatchers.Unconfined)
        layoutAt(0, 0)
        assertTrue(manager.supportsPredictiveItemAnimations())
        mailbox.submitMessages(rows.drop(1), Dispatchers.Unconfined)
        layoutAt(0, 0)
        manager.scrollToPositionWithOffset(11, -3)
        layoutAt(11, -3)
        val native = checkNotNull(manager.onSaveInstanceState())
        manager.scrollToPositionWithOffset(0, 0)
        layoutAt(0, 0)

        manager.onRestoreInstanceState(native)
        assertFalse(manager.supportsPredictiveItemAnimations())
        mailbox.submitMessages(rows, Dispatchers.Unconfined)
        layoutAt(11, -3)
        assertTrue(manager.supportsPredictiveItemAnimations())
    }

    @Test
    fun withShowAccountIndicator_shouldShowAccountIndicator() {
        val adapter = createAdapter(showAccountIndicator = true)

        val view = adapter.createAndBindView()

        assertThat(view.accountIndicatorView).isVisible()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @LooperMode(LooperMode.Mode.PAUSED)
    @org.robolectric.annotation.Config(sdk = [35], qualifiers = "w360dp-h780dp-mdpi")
    fun populatedMailboxPullReachesManualSyncAtTheStartAndAfterReturningToIt() {
        val previousVisibility = System.getProperty("robolectric.areWindowsMarkedVisible")
        System.setProperty("robolectric.areWindowsMarkedVisible", "true")
        // AndroidX delivers the refresh listener from its indicator View.onAnimationEnd().
        // Robolectric's simulated AnimationRunner advances transformations without that view callback.
        org.robolectric.shadows.ShadowView.setUseRealDrawTraversals(true)
        val events = MutableStateFlow(emptySet<InAppNotification>())
        startKoin { modules(module {
            single<Context> { activity.applicationContext }
            single<InAppNotificationStream> { object : InAppNotificationStream { override val notifications = events } }
        }) }
        try {
            val account = createLegacyAccount()
            val folderId = 12L
            val controller = mock<MessagingController>()
            val mail = HomeMailSynchronizer(FakeLegacyAccountManager(listOf(account)), FakeOutboxFolderManager(), controller)
            whenever(listItemListener.filterInAppNotificationEvents(any())).thenReturn(true)
            val adapter = createAdapter(showContactPicture = false)
            runBlocking {
                adapter.submitMessages(buildList {
                    add(MessageListViewItem.InAppNotificationBannerList)
                    repeat(40) { index ->
                        add(createMessageListItem(account = account, folderId = folderId,
                            uniqueId = index + 1L, messageUid = "fixture-$index"))
                    }
                }, Dispatchers.Unconfined)
            }

            activity.setTheme(R.style.Theme_Email_Light)
            activity.setContentView(R.layout.message_list_fragment)
            val root = activity.findViewById<ViewGroup>(R.id.message_list_coordinator)
            val surface = root.findViewById<SwipeRefreshLayout>(R.id.swiperefresh)
            val list = root.findViewById<RecyclerView>(R.id.message_list)
            list.layoutManager = MessageListLayoutManager(list.context)
            list.itemAnimator = MessageListItemAnimator()
            list.adapter = adapter
            var callbacks = 0
            surface.bindMessageListRefresh(list, "Sync account") {
                callbacks++
                mail.synchronize(setOf(account.id), null, mapOf(account.id to folderId), null) {}
            }
            activityController.start().resume().visible().windowFocusChanged(true)
            advancePausedFrames(300)
            val viewport = View.MeasureSpec.EXACTLY
            root.measure(View.MeasureSpec.makeMeasureSpec(360, viewport), View.MeasureSpec.makeMeasureSpec(640, viewport))
            root.layout(0, 0, 360, 640)
            fun settle() = advancePausedFrames(480)
            fun pull(expectRefresh: Boolean, afterRelease: () -> Unit = {}) {
                val first = list.findViewHolderForAdapterPosition(0)?.itemView
                val before = "firstTop=${first?.top} padding=${list.paddingTop} pending=${list.hasPendingAdapterUpdates()} " +
                    "canScroll=${surface.canChildScrollUp()} raw=${list.canScrollVertically(-1)} " +
                    "shown=${root.isShown} window=${root.windowVisibility} drawingTime=${root.drawingTime}"
                val down = SystemClock.uptimeMillis()
                fun touch(action: Int, y: Int) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 120f, y.toFloat(), 0)
                    try { root.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                touch(MotionEvent.ACTION_DOWN, 120)
                for (step in 1..8) {
                    advancePausedFrames(16)
                    touch(MotionEvent.ACTION_MOVE, 120 + 30 * step)
                }
                touch(MotionEvent.ACTION_UP, 360)
                assertTrue("Expected refresh=$expectRefresh on release. $before, measured=${root.height} surface=${surface.height}",
                    surface.isRefreshing == expectRefresh)
                afterRelease()
                settle()
                if (expectRefresh) {
                    val indicator = (0 until surface.childCount).map(surface::getChildAt).firstOrNull { it is ImageView }
                    assertTrue("Indicator animation after frames. $before, now=${root.drawingTime}, " +
                        "start=${indicator?.animation?.startTime} ended=${indicator?.animation?.hasEnded()}",
                        indicator?.animation?.hasEnded() != false)
                }
            }
            fun verifyPulls(count: Int) {
                assertThat(callbacks).isEqualTo(count)
                verify(controller, times(count)).synchronizeAccountForManualRefresh(eq(account.id), eq(folderId),
                    isNullArgument(), any())
            }

            val banner = list.findViewHolderForAdapterPosition(0)!!.itemView as FrameLayout
            assertThat(banner.getChildAt(0).visibility).isEqualTo(View.GONE)
            assertThat(banner.height).isEqualTo(0)
            // Ambient mailbox settlement does not own the gesture's pending spinner.
            val fragment = LegacyMessageListFragment()
            val host = mock<MessageListFragmentListener>()
            whenever(host.ownsMessageList(fragment)).thenReturn(true)
            ReflectionHelpers.setField(fragment, "swipeRefreshLayout", surface)
            ReflectionHelpers.setField(fragment, "fragmentListener", host)
            val status = InboxSyncStatus()
            val mailbox = InboxSyncStatus.Mailbox(account.id, folderId)
            val observation = status.observe(setOf(account.id), setOf(folderId), mailbox)
            val worker = status.work(mailbox)
            worker.start()
            pull(expectRefresh = true) {
                assertThat(callbacks).isEqualTo(0)
                worker.finish()
                val frame = observation.frames.value
                assertTrue(frame.settled > 0)
                ReflectionHelpers.callInstanceMethod<Unit>(
                    fragment, "setInboxAmbientProgress",
                    ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType!!, frame.busy),
                )
                verify(host).setMessageListProgressEnabled(fragment, false)
                assertTrue(surface.isRefreshing)
            }
            observation.close()
            verifyPulls(1)
            surface.isRefreshing = false
            settle()

            // Real drag away from the start must scroll messages without queuing another sync.
            list.scrollBy(0, 900)
            assertThat(surface.canChildScrollUp()).isTrue()
            pull(expectRefresh = false)
            verifyPulls(1)
            list.stopScroll()
            list.scrollBy(0, -3000)
            pull(expectRefresh = true)
            verifyPulls(2)
            surface.isRefreshing = false
            settle()

            // Restore with row 1 aligned exactly to the viewport. A zero-height row 0 has no earlier pixels.
            (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(1, 0)
            settle()
            assertFalse(surface.canChildScrollUp())

            events.value = setOf(runBlocking { AuthenticationErrorNotification(account.id, "Fixture", 0, true) })
            settle()
            val visibleBanner = list.findViewHolderForAdapterPosition(0)!!.itemView as FrameLayout
            assertThat(visibleBanner.getChildAt(0).visibility).isEqualTo(View.VISIBLE)
            assertTrue(visibleBanner.height > 2)
            assertFalse(surface.canChildScrollUp())
            list.scrollBy(0, visibleBanner.height / 2)
            assertThat(surface.canChildScrollUp()).isTrue()
            verifyPulls(2)
        } finally {
            activityController.pause().stop().destroy()
            stopKoin()
            org.robolectric.shadows.ShadowView.setUseRealDrawTraversals(false)
            if (previousVisibility == null) System.clearProperty("robolectric.areWindowsMarkedVisible")
            else System.setProperty("robolectric.areWindowsMarkedVisible", previousVisibility)
        }
    }

    @Test
    fun publicationFreezesTheRowOrderWithoutWrappingEachItem() {
        val original = createMessageListItem(uniqueId = 7)
        val source = mutableListOf(original)
        val rows = source.toViewItems(FeatureFlagProvider { FeatureFlagResult.Enabled })
        source.clear()
        assertEquals(2, rows.size)
        assertSame(MessageListViewItem.InAppNotificationBannerList, rows[0])
        assertSame(original, rows[1])
    }

    @Test
    fun indexSeparatesDecorationKindsFromSignedIdsAndRetainsDuplicatePolicy() {
        val banner = MessageListViewItem.InAppNotificationBannerList
        val footer = MessageListViewItem.Footer("More")
        val first = createMessageListItem(uniqueId = -1L)
        val second = createMessageListItem(uniqueId = 1L)
        val before = InboxRowIndex.EMPTY.next(listOf(banner, first, second, banner, footer, first), IntArray(6))
        assertEquals(2, before.size)
        assertEquals(5, before.position(-1L))
        assertEquals(2, before.position(1L))
        assertEquals(false, before.unambiguous)
        val positions = IntArray(4)
        val after = before.next(listOf(second, footer, first, banner), positions)
        assertEquals(listOf(2, 4, 5, 0), positions.toList())
        assertEquals(true, after.unambiguous)
        assertEquals(-1, after.position(0L))
        assertSame(InboxRowIndex.EMPTY, after.next(emptyList(), IntArray(0)))
    }

    @Test
    fun inlineBannerFollowsTheSubmittedRowsAcrossFlagChanges() = runTest {
        var flag: FeatureFlagResult = FeatureFlagResult.Enabled
        val provider = FeatureFlagProvider { flag }
        val messages = listOf(createMessageListItem())
        val adapter = createAdapter()
        val parent = FrameLayout(context)

        adapter.submitMessages(messages.toViewItems(provider), Dispatchers.Unconfined)
        flag = FeatureFlagResult.Disabled
        assertThat(adapter.getPosition(messages.single())).isEqualTo(1)
        val bannerType = adapter.getItemViewType(0)
        val banner = adapter.onCreateViewHolder(parent, bannerType)
        flag = FeatureFlagResult.Unavailable
        adapter.onBindViewHolder(banner, 0)
        adapter.onViewRecycled(banner)

        for (off in listOf(FeatureFlagResult.Disabled, FeatureFlagResult.Unavailable)) {
            flag = off
            adapter.submitMessages(messages.toViewItems(provider), Dispatchers.Unconfined)
            assertThat(adapter.itemCount).isEqualTo(1)
            assertThat(adapter.getPosition(messages.single())).isEqualTo(0)
        }

        flag = FeatureFlagResult.Enabled
        adapter.submitMessages(messages.toViewItems(provider), Dispatchers.Unconfined)
        flag = FeatureFlagResult.Disabled
        assertThat(adapter.getItemViewType(0)).isEqualTo(bannerType)
        adapter.onBindViewHolder(banner, 0)
    }

    @Test
    fun rowPositionTracksMessageIdentityThroughDateChangesAndReordering() {
        val adapter = createAdapter()
        val first = createMessageListItem(uniqueId = 8, messageUid = "first")
        val second = createMessageListItem(uniqueId = 9, messageUid = "second")
        adapter.replaceRows(
            MessageListViewItem.InAppNotificationBannerList,
            first,
            second,
        )
        assertThat(adapter.getPosition(first.copy(messageDate = 7L))).isEqualTo(1)

        adapter.replaceRows(
            second,
            first,
            MessageListViewItem.Footer("More"),
        )
        assertThat(adapter.getPosition(first)).isEqualTo(1)
        assertThat(adapter.getPosition(second)).isEqualTo(0)
        assertThat(adapter.getPosition(second.copy(messageUid = "another-message"))).isNull()
    }

    @Test
    fun focusedShortcutUsesTheCurrentFlagsAndCannotActOnAReusedStableId() {
        val adapter = createAdapter()
        val bound = createMessageListItem().copy(isRead = false)
        val updated = bound.copy(isRead = true, isInOutbox = true)
        adapter.replaceRows(updated)
        val current = requireNotNull(adapter.currentItem(bound))
        assertSame(updated, current)
        fun shortcut(request: InboxSelection.Action, folderOutbox: Boolean = false) =
            adapter.currentItem(bound)?.let { row ->
                InboxSelection.singleRowAction(request, row, folderOutbox) { error("Unexpected account lookup") }
            }
        assertThat(shortcut(InboxSelection.Action.Read)).isEqualTo(InboxSelection.Action.Unread)
        assertThat(shortcut(InboxSelection.Action.Archive)).isNull()
        assertThat(shortcut(InboxSelection.Action.Read, folderOutbox = true)).isNull()
        assertThat(shortcut(InboxSelection.Action.Delete, folderOutbox = true)).isEqualTo(InboxSelection.Action.Delete)
        adapter.replaceRows(bound.copy(isInOutbox = false))
        assertThat(shortcut(InboxSelection.Action.Delete)).isEqualTo(InboxSelection.Action.Delete)
        adapter.replaceRows(updated.copy(uidValidity = updated.uidValidity + 1))
        assertThat(shortcut(InboxSelection.Action.Delete)).isNull()
        assertThat(adapter.currentItem(bound)).isNull()
    }

    @Test
    fun archiveSwipeRequiresBothLiveCapabilitiesOnTheSameRow() {
        val adapter = createAdapter()
        val row = createMessageListItem()
        adapter.replaceRows(row)
        val swipe = SwipeActions(SwipeAction.None, SwipeAction.Archive)
        fun action(live: SwipeActions, capabilities: Long): InboxSelection.Action? {
            val current = adapter.currentItem(row) ?: return null
            if (swipe.currentCommand(live, ItemTouchHelper.RIGHT, row, current) != SwipeAction.Archive) return null
            return InboxSelection.singleRowAction(InboxSelection.Action.Archive, current, false) { capabilities }
        }
        val both = InboxSelection.CAN_MOVE or InboxSelection.HAS_ARCHIVE
        assertThat(action(swipe, both)).isEqualTo(InboxSelection.Action.Archive)
        assertThat(action(swipe, InboxSelection.CAN_MOVE)).isNull()
        assertThat(action(swipe, InboxSelection.HAS_ARCHIVE or InboxSelection.CAN_COPY)).isNull()
        for (notice in listOf(SwipeAction.ArchiveDisabled, SwipeAction.ArchiveSetupArchiveFolder)) {
            assertThat(action(SwipeActions(SwipeAction.None, notice), both)).isNull()
        }
        adapter.replaceRows(row.copy(uidValidity = row.uidValidity + 1))
        assertThat(action(swipe, both)).isNull()
    }

    @Test
    fun spamSwipeDoesNotRetargetAnArchiveOrRecycledRow() {
        val adapter = createAdapter()
        val row = createMessageListItem().copy(folderId = 1L shl 54)
        adapter.replaceRows(row)
        val swipe = SwipeActions(SwipeAction.Spam, SwipeAction.None)
        fun release(now: SwipeActions, caps: Long): InboxSelection.Action? {
            val bound = adapter.currentItem(row) ?: return null
            if (swipe.currentCommand(now, ItemTouchHelper.LEFT, row, bound) != SwipeAction.Spam) return null
            return InboxSelection.singleRowAction(InboxSelection.Action.Spam, bound, false) { caps }
        }
        val both = InboxSelection.CAN_MOVE or InboxSelection.HAS_SPAM
        assertThat(release(swipe, both)).isEqualTo(InboxSelection.Action.Spam)
        assertThat(release(swipe, InboxSelection.CAN_MOVE or InboxSelection.HAS_ARCHIVE)).isNull()
        assertThat(release(swipe, InboxSelection.CAN_COPY or InboxSelection.HAS_SPAM)).isNull()
        assertThat(release(SwipeActions(SwipeAction.Archive, SwipeAction.None), both)).isNull()
        adapter.replaceRows(row.copy(folderId = row.folderId + 1))
        assertThat(release(swipe, both)).isNull()
    }

    @Test
    fun oldDiffCannotReplaceNewerRowsSelectionOrFooter() = runTest {
        val adapter = createAdapter()
        val first = createMessageListItem(uniqueId = 8, messageUid = "first")
        val second = createMessageListItem(uniqueId = 9, messageUid = "second")
        adapter.replaceRows(first, second)
        val delayed = StandardTestDispatcher(testScheduler)
        val old = async(start = CoroutineStart.UNDISPATCHED) {
            adapter.submitMessages(listOf(second), delayed)
        }
        adapter.selectMessage(first)
        adapter.updateFooter("Load more")
        val updated = first.copy(threadCount = 4, isRead = true)
        val next = listOf(second, updated)
        assertTrue(adapter.submitMessages(next, Dispatchers.Unconfined))
        assertFalse(old.await())

        assertThat(adapter.viewItems).isEqualTo(next + MessageListViewItem.Footer("Load more"))
        assertThat(adapter.selectedMessages).isEqualTo(listOf(updated))
        assertThat(adapter.selectedCount).isEqualTo(4)
        assertThat(adapter.getPosition(updated)).isEqualTo(1)
    }

    @Test
    fun supersededGroupingCannotWidenSelectionAndCommittedGroupingRequiresReselection() = runTest {
        val adapter = createAdapter()
        val first = createMessageListItem(uniqueId = 8, messageUid = "first")
        val second = createMessageListItem(uniqueId = 9, messageUid = "second")
        val rows = listOf(first, second)
        adapter.submitMessages(rows, Dispatchers.Unconfined, threaded = false)
        adapter.selectMessage(first)
        val delayed = StandardTestDispatcher(testScheduler)
        val superseded = async(start = CoroutineStart.UNDISPATCHED) {
            adapter.submitMessages(rows.reversed(), delayed, threaded = true)
        }
        assertThat(adapter.committedThreading).isEqualTo(false)
        assertThat(adapter.selectedMessages).isEqualTo(listOf(first))
        adapter.submitMessages(rows, Dispatchers.Unconfined, threaded = false)
        assertFalse(superseded.await())
        assertThat(adapter.selectedMessages).isEqualTo(listOf(first))
        adapter.submitMessages(rows, Dispatchers.Unconfined, threaded = true)
        assertThat(adapter.committedThreading).isEqualTo(true)
        assertTrue(adapter.selected.isEmpty())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @LooperMode(LooperMode.Mode.PAUSED)
    fun physicalSwipeSurvivesPointerHandoffButCancelNeverCommits() = runTest {
        val mailbox = createAdapter(showContactPicture = false, showingThreadedList = false)
        val item = createMessageListItem(uniqueId = 8, messageUid = "one")
        mailbox.submitMessages(listOf(item), Dispatchers.Unconfined, threaded = false)
        mailbox.selectMessage(item)
        val listener = mock<MessageListSwipeListener>()
        val actions = MutableStateFlow(mapOf(item.account.id to SwipeActions(SwipeAction.None, SwipeAction.Delete)))
        val callback = MessageListSwipeCallback(
            context, backgroundScope, SwipeResourceProvider(context), { _, action -> action == SwipeAction.Delete },
            actions, mailbox, listener, listOf(item.account),
        )
        val list = RecyclerView(context).apply {
            layoutManager = MessageListLayoutManager(context)
            itemAnimator = null
            adapter = mailbox
        }
        val host = InboxSwipeHost(list, callback)
        testScheduler.runCurrent()
        withAttachedRow(list) {
            list.measureRow(320, View.LAYOUT_DIRECTION_RTL)
            val holder = checkNotNull(list.findViewHolderForAdapterPosition(0))
            val row = holder.itemView
            val initial = row.elevation
            val recyclable = holder.isRecyclable
            val down = SystemClock.uptimeMillis()
            fun motion(action: Int, firstId: Int, vararg fractions: Float): Boolean {
                val properties = Array(fractions.size) { MotionEvent.PointerProperties().apply {
                    id = firstId + it
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                } }
                val coords = Array(fractions.size) { MotionEvent.PointerCoords().apply {
                    x = list.width * fractions[it]
                    y = row.top + row.height / 2f
                } }
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, fractions.size,
                    properties, coords, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
                return try {
                    if (action == MotionEvent.ACTION_DOWN || !holder.wasSwiped) host.onInterceptTouchEvent(list, event)
                    else { host.onTouchEvent(list, event); true }
                } finally { event.recycle() }
            }
            assertFalse(motion(MotionEvent.ACTION_DOWN, 0, 0.1f))
            assertTrue(motion(MotionEvent.ACTION_MOVE, 0, 0.3f))
            motion(MotionEvent.ACTION_MOVE, 0, 0.5f)
            motion(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 0, 0.5f, 0.6f)
            motion(MotionEvent.ACTION_POINTER_UP, 0, 0.5f, 0.6f)
            motion(MotionEvent.ACTION_MOVE, 1, 0.9f)
            list.draw(Canvas(Bitmap.createBitmap(list.width, list.height, Bitmap.Config.ARGB_8888)))
            assertEquals(list.width * 0.8f, row.translationX, 0.01f)
            assertTrue(row.elevation > initial)
            motion(MotionEvent.ACTION_CANCEL, 1, 0.9f)
            // Interrupt the return while still translated beyond the release threshold.
            // DOWN/UP alone must not inherit the previous displacement or dispatch Delete.
            assertFalse(motion(MotionEvent.ACTION_DOWN, 0, 0.9f))
            motion(MotionEvent.ACTION_UP, 0, 0.9f)
            var sawFrame = false
            list.postOnAnimation { sawFrame = true }
            val looper = shadowOf(Looper.getMainLooper())
            repeat(48) { looper.idleFor(Duration.ofMillis(16)) }
            assertTrue(sawFrame)
            assertFalse(holder.wasSwiped)
            assertEquals(recyclable, holder.isRecyclable)
            assertEquals(initial, row.elevation, 0f)
            assertEquals(0f, row.translationX, 0f)
            verify(listener).onSwipeStarted(item, SwipeAction.Delete)
            verify(listener).onSwipeEnded(item)
            verify(listener, never()).onSwipeAction(any(), any())
            host.close()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun deferredSwipeCannotActOnARegroupedRowOrRestoreItsOldSelection() = runTest {
        val adapter = createAdapter(showingThreadedList = false)
        val item = createMessageListItem(uniqueId = 8, messageUid = "first")
        val rows = listOf(item)
        adapter.submitMessages(rows, Dispatchers.Unconfined, threaded = false)
        adapter.selectMessage(item)
        val holder = adapter.onCreateViewHolder(LinearLayout(context), 0) as NativeMessageViewHolder
        adapter.onBindViewHolder(holder, 0)
        val listener = mock<MessageListSwipeListener>()
        val actions = MutableStateFlow(mapOf(item.account.id to SwipeActions(SwipeAction.None, SwipeAction.Delete)))
        var supported = true
        var duringSupport: (() -> Unit)? = null
        val swipe = MessageListSwipeCallback(
            context, backgroundScope, SwipeResourceProvider(context), { _, _ -> duringSupport?.invoke(); supported },
            actions, adapter, listener, listOf(item.account),
        )
        swipe.onSwipeStarted(holder, ItemTouchHelper.RIGHT)
        verify(listener).onSwipeStarted(item, SwipeAction.Delete)

        adapter.submitMessages(rows, Dispatchers.Unconfined, threaded = true)
        assertNull(holder.actionableItem)
        adapter.onBindViewHolder(holder, 0)
        swipe.onSwipeDirectionChanged(holder, ItemTouchHelper.RIGHT)
        swipe.onSwiped(holder, ItemTouchHelper.RIGHT)
        swipe.onSwipeEnded(holder)
        verify(listener, never()).onSwipeActionChanged(any(), any(), any())
        verify(listener, never()).onSwipeAction(any(), any())
        verify(listener).resetObsoleteSwipe(holder)
        verify(listener).onSwipeEnded(null)

        // The row and grouping still match, but settings can change before the
        // posted release runs. A swipe that started as Delete never dispatches Spam.
        swipe.onSwipeStarted(holder, ItemTouchHelper.RIGHT)
        val original = actions.value
        actions.value = mapOf(item.account.id to SwipeActions(SwipeAction.None, SwipeAction.Spam))
        assertFalse(swipe.removes(holder, ItemTouchHelper.RIGHT))
        swipe.onSwiped(holder, ItemTouchHelper.RIGHT)
        verify(listener, never()).onSwipeAction(item, SwipeAction.Spam)
        verify(listener, never()).onSwipeAction(item, SwipeAction.Delete)
        swipe.onSwipeEnded(holder)
        actions.value = emptyMap()
        assertThat(swipe.getMovementFlags(RecyclerView(context), holder)).isEqualTo(0)
        actions.value = original
        swipe.onSwipeStarted(holder, ItemTouchHelper.RIGHT)
        // Replace the setting *during* the release capability check. The old action
        // must not fire and its replacement was never the command displayed.
        duringSupport = { actions.value = mapOf(item.account.id to SwipeActions(SwipeAction.None, SwipeAction.Move)) }
        swipe.onSwiped(holder, ItemTouchHelper.RIGHT)
        verify(listener, never()).onSwipeAction(item, SwipeAction.Delete)
        verify(listener, never()).onSwipeAction(item, SwipeAction.Move)
        duringSupport = null
        swipe.onSwipeEnded(holder)
        actions.value = original
        swipe.onSwipeStarted(holder, ItemTouchHelper.RIGHT)
        supported = false
        swipe.onSwiped(holder, ItemTouchHelper.RIGHT)
        verify(listener, never()).onSwipeAction(item, SwipeAction.Delete)
        swipe.onSwipeEnded(holder)

        supported = true
        swipe.onSwipeStarted(holder, ItemTouchHelper.RIGHT)
        adapter.submitMessages(rows, Dispatchers.Unconfined, threaded = true)
        swipe.onSwiped(holder, ItemTouchHelper.RIGHT)
        verify(listener).onSwipeAction(item, SwipeAction.Delete)

        swipe.onSwipeEnded(holder)
        swipe.onSwipeStarted(holder, ItemTouchHelper.RIGHT)
        val replacement = item.copy(uidValidity = item.uidValidity + 1)
        adapter.submitMessages(listOf(replacement), Dispatchers.Unconfined, threaded = true)
        adapter.onBindViewHolder(holder, 0)
        swipe.onSwiped(holder, ItemTouchHelper.RIGHT)
        verify(listener, never()).onSwipeAction(replacement, SwipeAction.Delete)
        swipe.onSwipeEnded(holder)

        // The identity is still valid, but the opposite of the displayed flag
        // is not the operation the user started. An unrelated flag is harmless.
        for (command in listOf(SwipeAction.ToggleRead, SwipeAction.ToggleStar)) {
            val changed = if (command == SwipeAction.ToggleRead) replacement.copy(isRead = !replacement.isRead)
                else replacement.copy(isStarred = !replacement.isStarred)
            val other = if (command == SwipeAction.ToggleStar) replacement.copy(isRead = !replacement.isRead)
                else replacement.copy(isStarred = !replacement.isStarred)
            actions.value = mapOf(item.account.id to SwipeActions(SwipeAction.None, command))
            for (updated in listOf(changed, other)) {
                adapter.submitMessages(listOf(replacement), Dispatchers.Unconfined, threaded = true)
                adapter.onBindViewHolder(holder, 0)
                swipe.onSwipeStarted(holder, ItemTouchHelper.RIGHT)
                adapter.submitMessages(listOf(updated), Dispatchers.Unconfined, threaded = true)
                adapter.onBindViewHolder(holder, 0)
                swipe.onSwiped(holder, ItemTouchHelper.RIGHT)
                if (updated === changed) verify(listener, never()).onSwipeAction(updated, command)
                else verify(listener).onSwipeAction(updated, command)
                swipe.onSwipeEnded(holder)
            }
        }
    }

    @Test
    fun rowAppearanceTracksImportedDisplayAndInPlaceFontsWithoutChangingCommittedGrouping() {
        val fonts = FontSizes()
        val settings = MessageListRowSettings(fonts, showAccountIndicator = true)
        val initial = DisplaySettings()
        assertTrue(settings.update(initial))
        val flat = settings.forGrouping(false)
        val threaded = settings.forGrouping(true)
        repeat(100) {
            assertSame(flat, settings.forGrouping(false))
            assertSame(threaded, settings.forGrouping(true))
        }
        assertFalse(settings.update(initial))

        val visual = initial.visualSettings
        val imported = initial.copy(
            visualSettings = visual.copy(
                messageListSettings = visual.messageListSettings.copy(
                    previewLines = 0, dateTimeFormat = MessageListDateTimeFormat.ISO,
                ),
            ),
        )
        assertTrue(settings.update(imported))
        assertThat(settings.dateTimeFormat).isEqualTo(MessageListDateTimeFormat.ISO)
        for (grouped in listOf(false, true)) {
            val current = settings.forGrouping(grouped)
            assertThat(current.excerptLines).isEqualTo(0)
            assertThat(current.dateTimeFormat).isEqualTo(settings.dateTimeFormat)
            assertTrue(current.showAccountIndicator)
            assertThat(current.groupConversations).isEqualTo(grouped)
        }
        val published = settings.forGrouping(false)
        fonts.messageListSender = LARGE
        // A late rebind sees the mutation; it doesn't swallow the pending refresh for detached holders.
        assertThat(settings.forGrouping(true).typography.senderSizeSp).isEqualTo(LARGE.toFloat())
        assertThat(published.typography.senderSizeSp).isNull()
        assertTrue(settings.update(imported))
        assertThat(settings.forGrouping(false).typography.senderSizeSp).isEqualTo(LARGE.toFloat())
        assertSame(settings.forGrouping(false).typography, settings.forGrouping(true).typography)
        assertFalse(settings.update(imported))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun retiredSwipeRendererUnsubscribesBeforeReplacementCollects() = runTest {
        val swipeContext = ContextThemeWrapper(context, R.style.Theme_Email_Light)
        val item = createMessageListItem(uniqueId = 8)
        val actions = MutableStateFlow(mapOf(item.account.id to SwipeActions(SwipeAction.None, SwipeAction.Delete)))
        val adapter = createAdapter()
        repeat(3) {
            val viewScope = CoroutineScope(Job() + StandardTestDispatcher(testScheduler))
            try {
                MessageListSwipeCallback(
                    swipeContext, viewScope, SwipeResourceProvider(swipeContext), { _, _ -> true },
                    actions, adapter, mock(), listOf(item.account),
                )
                testScheduler.runCurrent()
                assertThat(actions.subscriptionCount.value).isEqualTo(1)
            } finally {
                viewScope.cancel()
                testScheduler.runCurrent()
            }
            assertThat(actions.subscriptionCount.value).isEqualTo(0)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun completedSwipePaintsOnlyTheStripExposedByTheTranslatedRow() = runTest {
        val swipeContext = ContextThemeWrapper(context, R.style.Theme_Email_Light)
        val adapter = createAdapter()
        val item = createMessageListItem(uniqueId = 8)
        adapter.replaceRows(item)
        val holder = adapter.onCreateViewHolder(LinearLayout(context), 0)
        adapter.onBindViewHolder(holder, 0)
        holder.itemView.layout(0, 0, 200, 60)
        val actions = MutableStateFlow(mapOf(item.account.id to SwipeActions(SwipeAction.Delete, SwipeAction.Delete)))
        val swipe = MessageListSwipeCallback(
            swipeContext, backgroundScope, SwipeResourceProvider(swipeContext), { _, _ -> true },
            actions, adapter, mock(), listOf(item.account),
        )
        testScheduler.runCurrent()
        checkNotNull(swipe.onSwipeStarted(holder, ItemTouchHelper.RIGHT))
        val recyclerView = RecyclerView(context)
        val bitmap = Bitmap.createBitmap(200, 60, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        swipe.onChildDraw(canvas, recyclerView, holder, 24f, 0f, ItemTouchHelper.ACTION_STATE_SWIPE, false, true)
        assertTrue(Color.alpha(bitmap.getPixel(12, 30)) > 0)
        assertTrue("Swipe paint must stop at the exposed strip", bitmap.getPixel(100, 30) == Color.TRANSPARENT)

        bitmap.eraseColor(Color.TRANSPARENT)
        swipe.onChildDraw(canvas, recyclerView, holder, -24f, 0f, ItemTouchHelper.ACTION_STATE_SWIPE, false, true)
        assertTrue(Color.alpha(bitmap.getPixel(188, 30)) > 0)
        assertTrue("Swipe paint must stop at the exposed strip", bitmap.getPixel(100, 30) == Color.TRANSPARENT)
        swipe.onSwipeEnded(holder)
        swipe.clearView(recyclerView, holder)
    }

    @Test
    fun mailboxGenerationChangeRetiresSelectionEvenWhenTheUidAndDatabaseIdMatch() {
        val adapter = createAdapter()
        val original = createMessageListItem(uniqueId = 8).copy(uidValidity = 21L)
        adapter.replaceRows(original)
        adapter.selectMessage(original)

        val replacement = original.copy(uidValidity = 22L)
        adapter.replaceRows(replacement)
        assertThat(adapter.getPosition(original)).isNull()
        assertThat(adapter.getPosition(replacement)).isEqualTo(0)
        assertThat(adapter.selectedCount).isEqualTo(0)
    }

    @Test
    fun restoredAndLiveSelectionsKeepOnlyTheOriginalRowsAndThreadRoots() {
        val account = createLegacyAccount()
        val originals = (1L..7L).map { id ->
            createMessageListItem(account = account, uniqueId = id, databaseId = id, folderId = 12L,
                messageUid = id.toString(), threadRoot = id, threadCount = 2).copy(uidValidity = 18L)
        }
        val adapter = createAdapter()
        adapter.replaceRows(*originals.toTypedArray())
        adapter.selectAll()
        val state = android.os.Bundle()
        MessageListSelectionState().save(state, adapter.captureSelection())

        val otherAccount = account.copy(id = AccountIdFactory.of("3beb6b85-35f4-43be-a3d3-4d7367af0e77"))
        val replacements = listOf(
            originals[0].copy(isRead = true, threadCount = 3, subject = "Updated"),
            originals[1].copy(messageUid = "replacement"),
            originals[2].copy(uidValidity = 19L),
            originals[3].copy(folderId = 13L),
            originals[4].copy(account = otherAccount),
            originals[5].copy(threadRoot = 20L),
            originals[6].copy(databaseId = 21L),
        ).reversed().toTypedArray()
        adapter.replaceRows(*replacements)
        val survivor = replacements.last()
        assertThat(adapter.selectedMessages).isEqualTo(listOf(survivor))
        assertThat(adapter.selectedCount).isEqualTo(3)

        val restored = createAdapter()
        restored.replaceRows(*replacements)
        val selection = checkNotNull(MessageListSelectionState().restore(state))
        restored.restoreSelection(selection)
        assertThat(restored.selectedMessages).isEqualTo(listOf(survivor))
        assertThat(restored.selectedCount).isEqualTo(3)

        val flat = createAdapter(showingThreadedList = false)
        flat.replaceRows(*replacements)
        flat.restoreSelection(selection)
        assertThat(flat.selectedCount).isEqualTo(0)
        flat.selectMessage(survivor)
        val individual = checkNotNull(flat.captureSelection())
        val rethreaded = survivor.copy(threadRoot = 120L)
        flat.replaceRows(rethreaded)
        flat.clearSelected()
        flat.restoreSelection(individual)
        assertThat(flat.selectedMessages).isEqualTo(listOf(rethreaded))
        assertThat(flat.selectedCount).isEqualTo(1)
    }

    @Test
    fun missingOrIncompleteSavedProofCannotRestoreASelection() {
        val old = android.os.Bundle().apply {
            putLongArray("selectedMessages", longArrayOf(1))
            putBoolean("selectedMessagesThreaded", false)
        }
        assertThat(MessageListSelectionState().restore(old)).isNull()

        val adapter = createAdapter()
        val row = createMessageListItem(uniqueId = 1)
        adapter.replaceRows(row)
        adapter.selectMessage(row)
        val state = android.os.Bundle()
        MessageListSelectionState().save(state, adapter.captureSelection())
        checkNotNull(state.getBundle("selectedRowIdentities")).putLongArray("uidValidities", longArrayOf())
        adapter.clearSelected()
        adapter.restoreSelection(checkNotNull(MessageListSelectionState().restore(state)))
        assertThat(adapter.selectedCount).isEqualTo(0)
    }

    @Test
    fun selectionPreservesActionOrderAndExactIdsAcrossSlotCollisionsAndRestore() {
        val adapter = createAdapter()
        val first = createMessageListItem(uniqueId = Long.MIN_VALUE, messageUid = "a", threadCount = 2)
        val second = first.copy(uniqueId = 0L, messageUid = "b", threadCount = 3)
        adapter.replaceRows(second, first)
        adapter.selectMessage(first)
        adapter.selectMessage(second)
        val before = adapter.selected
        assertThat(adapter.selectedMessages).isEqualTo(listOf(first, second))
        assertTrue(adapter.isSelected(first) && adapter.isSelected(second))
        assertFalse(adapter.isSelected(first.copy(uniqueId = 9L)))
        val saved = checkNotNull(adapter.captureSelection())
        adapter.toggleSelection(first)
        assertThat(adapter.selectedMessages).isEqualTo(listOf(second))
        assertThat(before.toList()).isEqualTo(listOf(Long.MIN_VALUE, 0L))
        adapter.restoreSelection(saved)
        assertThat(adapter.selectedMessages).isEqualTo(listOf(first, second))
        assertThat(adapter.selectedCount).isEqualTo(5)
        saved.rows.putLongArray("ids", longArrayOf(0L, 0L))
        adapter.restoreSelection(saved)
        assertTrue(adapter.selected.isEmpty())
    }

    @Test
    fun largeSelectAllRestoresOnlyWithItsRetainedOwnerAndMatchingToken() {
        val item = createMessageListItem()
        val all = (1L..700L).map { id ->
            item.copy(databaseId = id, uniqueId = id, messageUid = id.toString())
        }.toTypedArray()
        val adapter = createAdapter(showingThreadedList = false)
        adapter.replaceRows(*all)
        adapter.selectAll()
        val selected = checkNotNull(adapter.captureSelection())
        val owner = MessageListSelectionState()
        val state = android.os.Bundle()
        owner.save(state, selected)
        val parcel = android.os.Parcel.obtain()
        try {
            parcel.writeBundle(state)
            assertThat(parcel.dataSize() < 1024).isTrue()
        } finally {
            parcel.recycle()
        }
        assertThat(MessageListSelectionState().restore(state)).isNull()
        adapter.clearSelected()
        adapter.restoreSelection(checkNotNull(owner.restore(state)))
        assertThat(adapter.selectedCount).isEqualTo(all.size)

        val newer = android.os.Bundle()
        owner.save(newer, selected)
        assertThat(owner.restore(state)).isNull()
    }

    @Test
    fun prospectiveActionUsesCommittedRowsWithoutChangingContextualSelection() = runTest {
        val adapter = createAdapter()
        val target = createMessageListItem(uniqueId = 8, messageUid = "target").copy(threadCount = 0)
        val other = createMessageListItem(uniqueId = 9, messageUid = "other").copy(threadCount = 5)
        val ids = setOf(target.uniqueId)
        val flat = listOf(target, other)
        adapter.submitMessages(flat, Dispatchers.Unconfined, threaded = false)
        assertThat(adapter.selectionOf(ids).messageCount).isEqualTo(1)
        val grouped = listOf(target.copy(threadCount = 7), other)
        adapter.submitMessages(grouped, Dispatchers.Unconfined, threaded = true)
        adapter.selectMessage(other)
        assertThat(adapter.selectionOf(ids).messageCount).isEqualTo(7)
        assertThat(adapter.selectedCount).isEqualTo(5)
        assertThat(adapter.selectedMessages).isEqualTo(listOf(other))
    }

    @Test
    fun selectedThreadCountUpdatesWhenTheListRefreshes() {
        val adapter = createAdapter()
        val item = createMessageListItem(uniqueId = 8, threadCount = 2)
        adapter.replaceRows(item)
        adapter.selectMessage(item)
        assertThat(adapter.selectedCount).isEqualTo(2)

        val updated = item.copy(threadCount = 3)
        adapter.replaceRows(updated)
        assertThat(adapter.selectedCount).isEqualTo(3)
        assertThat(adapter.selectedMessages).isEqualTo(listOf(updated))
    }

    @Test
    fun withoutShowAccountIndicator_shouldHideAccountIndicator() {
        val adapter = createAdapter(showAccountIndicator = false)

        val view = adapter.createAndBindView()

        assertThat(view.accountIndicatorView).isGone()
    }

    @Test
    fun starActionIsVisibleForBothReadAndUnreadRows() {
        val adapter = createAdapter()
        for (read in listOf(false, true)) {
            val row = adapter.createAndBindView(createMessageListItem().copy(isRead = read))
            assertThat(row.starView).isVisible()
        }
    }

    @Test
    fun withStarsAndStarredMessage_shouldSetStarViewToSelected() {
        val adapter = createAdapter()
        val messageListItem = createMessageListItem(isStarred = true)

        val view = adapter.createAndBindView(messageListItem)

        assertThat(view.starView).isSelected()
    }

    @Test
    fun withStarsAndUnstarredMessage_shouldNotSetStarViewToSelected() {
        val adapter = createAdapter()
        val messageListItem = createMessageListItem(isStarred = false)

        val view = adapter.createAndBindView(messageListItem)

        assertThat(view.starView).isNotSelected()
    }

    @Test
    fun withoutShowContactPicture_shouldHideContactPictureView() {
        val adapter = createAdapter(showContactPicture = false)

        val view = adapter.createAndBindView()

        assertThat(view.contactPictureContainerView).isGone()
    }

    @Test
    fun withShowContactPicture_shouldShowContactPictureView() {
        val adapter = createAdapter(showContactPicture = true)

        val view = adapter.createAndBindView()

        assertThat(view.contactPictureContainerView).isVisible()
    }

    @Test
    fun withThreadCountOne_shouldHideThreadCountView() {
        val adapter = createAdapter()
        val messageListItem = createMessageListItem(threadCount = 1)

        val view = adapter.createAndBindView(messageListItem)

        assertThat(view.threadCountView).isGone()
    }

    @Test
    fun withThreadCountGreaterOne_shouldShowThreadCountViewWithExpectedValue() {
        val adapter = createAdapter()
        val messageListItem = createMessageListItem(threadCount = 13)

        val view = adapter.createAndBindView(messageListItem)

        assertThat(view.threadCountView).isVisible()
        assertThat(view.threadCountView.textString).isEqualTo("13")
    }

    @Test
    fun withoutSenderAboveSubject_shouldShowSubjectInFirstLine() {
        val adapter = createAdapter(senderAboveSubject = false)
        val messageListItem = createMessageListItem(subject = "Subject")

        val view = adapter.createAndBindView(messageListItem)

        assertThat(view.firstLineView.textString).isEqualTo("Subject")
    }

    @Test
    fun withSenderAboveSubject_shouldShowDisplayNameInFirstLine() {
        val adapter = createAdapter(senderAboveSubject = true)
        val messageListItem = createMessageListItem(displayName = "Display Name")

        val view = adapter.createAndBindView(messageListItem)

        assertThat(view.firstLineView.textString).isEqualTo("Display Name")
    }

    @Test
    fun withoutSenderAboveSubjectAndZeroPreviewLines_shouldShowDisplayNameInSecondLine() {
        val adapter = createAdapter(senderAboveSubject = false, previewLines = 0)
        val messageListItem = createMessageListItem(displayName = "Display Name")

        val view = adapter.createAndBindView(messageListItem)

        assertThat(view.secondLineView.textString).isEqualTo("Display Name")
    }

    @Test
    fun withoutSenderAboveSubjectAndPreviewLines_shouldShowDisplayNameAndPreviewInSecondLine() {
        val adapter = createAdapter(senderAboveSubject = false, previewLines = 1)
        val messageListItem = createMessageListItem(displayName = "Display Name", previewText = "Preview")

        val view = adapter.createAndBindView(messageListItem)

        assertThat(view.secondLineView.textString).isEqualTo(secondLine("Display Name", "Preview"))
    }

    @Test
    fun withSenderAboveSubjectAndZeroPreviewLines_shouldShowSubjectInSecondLine() {
        val adapter = createAdapter(senderAboveSubject = true, previewLines = 0)
        val messageListItem = createMessageListItem(subject = "Subject")

        val view = adapter.createAndBindView(messageListItem)

        assertThat(view.secondLineView.textString).isEqualTo("Subject")
    }

    @Test
    fun withSenderAboveSubjectAndPreviewLines_shouldShowSubjectAndPreviewInSecondLine() {
        val adapter = createAdapter(senderAboveSubject = true, previewLines = 1)
        val messageListItem = createMessageListItem(subject = "Subject", previewText = "Preview")

        val view = adapter.createAndBindView(messageListItem)

        assertThat(view.secondLineView.textString).isEqualTo(secondLine("Subject", "Preview"))
    }

    @Test
    fun withMissingSubject_shouldDisplayNoSubjectIndicator() {
        val adapter = createAdapter(senderAboveSubject = false)
        val messageListItem = createMessageListItem(subject = null)

        val view = adapter.createAndBindView(messageListItem)

        assertThat(view.firstLineView.textString).isMissingSubjectText()
    }

    @Test
    fun withEmptySubject_shouldDisplayNoSubjectIndicator() {
        val adapter = createAdapter(senderAboveSubject = false)
        val messageListItem = createMessageListItem(subject = "")

        val view = adapter.createAndBindView(messageListItem)

        assertThat(view.firstLineView.textString).isMissingSubjectText()
    }

    @Test
    fun withoutAttachments_shouldHideAttachmentCountView() {
        val adapter = createAdapter()
        val messageListItem = createMessageListItem(hasAttachments = false)

        val view = adapter.createAndBindView(messageListItem)

        assertThat(view.attachmentCountView).isGone()
    }

    @Test
    fun withAttachments_shouldShowAttachmentCountView() {
        val adapter = createAdapter()
        val messageListItem = createMessageListItem(hasAttachments = true)

        val view = adapter.createAndBindView(messageListItem)

        assertThat(view.attachmentCountView).isVisible()
    }

    @Test
    fun withoutSenderAboveSubjectAndDefaultFontSize_shouldNotSetTextSizeOfFirstLineView() {
        val adapter = createAdapter(
            fontSizes = createFontSizes(subject = FONT_DEFAULT),
            senderAboveSubject = false,
        )

        val view = adapter.createAndBindView()

        assertThat(view.firstLineView.textSize).isEqualTo(FIRST_LINE_DEFAULT_FONT_SIZE)
    }

    @Test
    fun withoutSenderAboveSubjectAndNonDefaultFontSize_shouldSetTextSizeOfFirstLineView() {
        val adapter = createAdapter(
            fontSizes = createFontSizes(subject = LARGE),
            senderAboveSubject = false,
        )

        val view = adapter.createAndBindView()

        assertThat(view.firstLineView.textSize).isEqualTo(22f)
    }

    @Test
    fun withSenderAboveSubjectAndDefaultFontSize_shouldNotSetTextSizeOfFirstLineView() {
        val adapter = createAdapter(
            fontSizes = createFontSizes(sender = FONT_DEFAULT),
            senderAboveSubject = true,
        )

        val view = adapter.createAndBindView()

        assertThat(view.firstLineView.textSize).isEqualTo(FIRST_LINE_DEFAULT_FONT_SIZE)
    }

    @Test
    fun withSenderAboveSubjectAndNonDefaultFontSize_shouldSetTextSizeOfFirstLineView() {
        val adapter = createAdapter(
            fontSizes = createFontSizes(sender = LARGE),
            senderAboveSubject = true,
        )

        val view = adapter.createAndBindView()

        assertThat(view.firstLineView.textSize).isEqualTo(22f)
    }

    @Test
    fun withoutSenderAboveSubjectAndDefaultFontSize_shouldNotSetTextSizeSpanInSecondLineView() {
        val adapter = createAdapter(
            fontSizes = createFontSizes(sender = FONT_DEFAULT),
            senderAboveSubject = false,
        )

        val view = adapter.createAndBindView()

        assertThat(view.secondLineView.text).firstAbsoluteSizeSpanValue().isNull()
    }

    @Test
    fun withoutSenderAboveSubjectAndNonDefaultFontSize_shouldSetTextSizeSpanInSecondLineView() {
        val adapter = createAdapter(
            fontSizes = createFontSizes(sender = LARGE),
            senderAboveSubject = false,
        )

        val view = adapter.createAndBindView()

        assertThat(view.secondLineView.text).firstAbsoluteSizeSpanValue().isEqualTo(22)
    }

    @Test
    fun withSenderAboveSubjectAndDefaultFontSize_shouldNotSetTextSizeSpanInSecondLineView() {
        val adapter = createAdapter(
            fontSizes = createFontSizes(subject = FONT_DEFAULT),
            senderAboveSubject = true,
        )

        val view = adapter.createAndBindView()

        assertThat(view.secondLineView.text).firstAbsoluteSizeSpanValue().isNull()
    }

    @Test
    fun withSenderAboveSubjectAndNonDefaultFontSize_shouldSetTextSizeSpanInSecondLineView() {
        val adapter = createAdapter(
            fontSizes = createFontSizes(subject = LARGE),
            senderAboveSubject = true,
        )

        val view = adapter.createAndBindView()

        assertThat(view.secondLineView.text).firstAbsoluteSizeSpanValue().isEqualTo(22)
    }

    @Test
    fun dateWithDefaultFontSize_shouldNotSetTextSizeOfDateView() {
        val adapter = createAdapter(fontSizes = createFontSizes(date = FONT_DEFAULT))

        val view = adapter.createAndBindView()

        assertThat(view.dateView.textSize).isEqualTo(DATE_DEFAULT_FONT_SIZE)
    }

    @Test
    fun dateWithNonDefaultFontSize_shouldSetTextSizeOfDateView() {
        val adapter = createAdapter(fontSizes = createFontSizes(date = LARGE))

        val view = adapter.createAndBindView()

        assertThat(view.dateView.textSize).isEqualTo(22f)
    }

    @Test
    @LooperMode(LooperMode.Mode.PAUSED)
    fun retainedRowFormatsThePublishedTimestampAtEachBind() {
        val timestamps = mutableListOf<Long>()
        var label = "Today"
        val adapter = createAdapter(formatDate = { timestamp ->
            timestamps += timestamp
            "$label $timestamp"
        })
        val first = createMessageListItem(messageDate = 7L, internalDate = 91L)
        val root = adapter.createAndBindView(first)
        val holder = root.tag as NativeMessageViewHolder
        val date = root.dateView
        assertSame(first, holder.actionableItem)
        assertThat(date.textString).isEqualTo("Today 7")

        label = "Yesterday"
        adapter.refreshRowAppearance()
        adapter.onBindViewHolder(holder, 0)
        assertThat(date.textString).isEqualTo("Yesterday 7")

        val next = first.copy(messageDate = 17L)
        adapter.replaceRows(next)
        adapter.onBindViewHolder(holder, 0)
        assertSame(next, holder.actionableItem)
        assertSame(date, root.dateView)
        assertThat(date.textString).isEqualTo("Yesterday 17")
        assertThat(timestamps).isEqualTo(listOf(7L, 7L, 17L))
        withAttachedRow(root as ViewGroup) {
            assertThat(date.createAccessibilityNodeInfo().text.toString()).isEqualTo("Yesterday 17")
        }
    }

    @Test
    fun previewWithDefaultFontSize_shouldNotSetTextSizeOfSecondLineView() {
        val adapter = createAdapter(
            fontSizes = createFontSizes(preview = FONT_DEFAULT),
            previewLines = 1,
        )

        val view = adapter.createAndBindView()

        assertThat(view.secondLineView.textSize).isEqualTo(SECOND_LINE_DEFAULT_FONT_SIZE)
    }

    @Test
    fun previewWithNonDefaultFontSize_shouldSetTextSizeOfSecondLineView() {
        val adapter = createAdapter(
            fontSizes = createFontSizes(preview = LARGE),
            previewLines = 1,
        )

        val view = adapter.createAndBindView()

        assertThat(view.secondLineView.textSize).isEqualTo(22f)
    }

    @Test
    fun encryptedPreview_shouldUseLocalizedPlaceholder() {
        val adapter = createAdapter(senderAboveSubject = true, previewLines = 2)
        val item = createMessageListItem(subject = "Subject", previewText = "Private preview", isMessageEncrypted = true)

        val view = adapter.createAndBindView(item)

        assertThat(view.secondLineView.textString).isEqualTo(
            secondLine("Subject", context.getString(R.string.preview_encrypted)),
        )
    }

    @Test
    fun threadedSubject_shouldStripReplyPrefix() {
        val adapter = createAdapter(showingThreadedList = true)
        val view = adapter.createAndBindView(createMessageListItem(subject = "Re: Subject", threadCount = 2))

        assertThat(view.firstLineView.textString).isEqualTo("Subject")
    }

    @Test
    fun unthreadedSubject_shouldPreserveReplyPrefixAndHideThreadCount() {
        val adapter = createAdapter(showingThreadedList = false)
        val view = adapter.createAndBindView(createMessageListItem(subject = "Re: Subject", threadCount = 2))

        assertThat(view.firstLineView.textString).isEqualTo("Re: Subject")
        assertThat(view.threadCountView).isGone()
    }

    @Test
    fun unreadFirstLine_shouldRetainLocalizedAccessibilityDescription() {
        val adapter = createAdapter(senderAboveSubject = true)
        val view = adapter.createAndBindView(createMessageListItem(displayName = "Display Name", isRead = false))

        assertThat(view.firstLineView.contentDescription).isEqualTo(
            context.getString(R.string.message_list_content_description_unread_prefix, "Display Name"),
        )
    }

    @Test
    fun readFirstLine_shouldNotAnnounceUnread() {
        val view = createAdapter().createAndBindView(createMessageListItem(isRead = true))

        assertThat(view.firstLineView.contentDescription).isNull()
    }

    @Test
    fun nativeMessageClick_shouldOpenBoundItem() {
        val item = createMessageListItem(uniqueId = 17L)
        val view = createAdapter().createAndBindView(item)

        (view as ViewGroup).getChildAt(0).performClick()

        verify(listItemListener).onMessageClicked(item)
    }

    @Test
    fun nativeLongClick_shouldToggleBoundItemSelection() {
        val item = createMessageListItem(uniqueId = 17L)
        val view = createAdapter().createAndBindView(item)

        (view as ViewGroup).getChildAt(0).performLongClick()

        verify(listItemListener).onToggleMessageSelection(item)
    }

    @Test
    fun nativeStarClick_shouldPublishDesiredStateForCurrentBoundItem() {
        val item = createMessageListItem(uniqueId = 17L)
        val view = createAdapter().createAndBindView(item)

        val star = view.starView
        star.performClick()
        verify(listItemListener).onSetMessageStarred(item, true)

        val starred = item.copy(isStarred = true)
        (view.tag as NativeMessageViewHolder).bind(starred, isActive = false, isSelected = false, formattedReceivedAt = "12:34")
        star.performClick()
        verify(listItemListener).onSetMessageStarred(starred, false)
    }

    @Test
    fun nativeAvatarClick_shouldToggleBoundItemSelection() {
        val item = createMessageListItem(uniqueId = 17L)
        val view = createAdapter().createAndBindView(item)

        view.contactPictureContainerView.performClick()

        verify(listItemListener).onToggleMessageSelection(item)
    }

    @Test
    fun selectedMessageWithHiddenAvatars_shouldKeepAvatarHidden() {
        val item = createMessageListItem(uniqueId = 17L)
        val adapter = createAdapter(showContactPicture = false)
        adapter.replaceRows(item)
        adapter.selectMessage(item)

        val view = adapter.createAndBindView(item)

        assertThat(view.contactPictureContainerView).isGone()
    }

    @Test
    fun contactNameColor_shouldSurviveBothSenderPositions() {
        val contactColor = 0xff2a7a4b.toInt()
        val sender = SpannableString("Display Name").apply {
            setSpan(ForegroundColorSpan(contactColor), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val item = createMessageListItem(displayName = sender, previewText = "Preview")
        for (senderAboveSubject in listOf(true, false)) {
            val view = createAdapter(senderAboveSubject = senderAboveSubject, previewLines = 1)
                .createAndBindView(item)
            val text = if (senderAboveSubject) view.firstLineView.text else view.secondLineView.text
            val colorSpans = (text as Spanned).getSpans(0, sender.length, ForegroundColorSpan::class.java)

            assertThat(colorSpans.first { text.getSpanStart(it) == 0 }.foregroundColor).isEqualTo(contactColor)
        }
    }

    @Test
    fun visibleAvatar_shouldBuildAsyncContactImageModel() {
        val item = createMessageListItem()
        createAdapter(showContactPicture = true).createAndBindView(item)

        verify(contactsPictureLoader).contactImageModel(requireNotNull(item.displayAddress))
    }

    @Test
    fun hiddenAvatar_shouldNotBuildContactImageModel() {
        createAdapter(showContactPicture = false).createAndBindView()

        verifyNoInteractions(contactsPictureLoader)
    }

    @Test
    fun narrowHeader_shouldKeepCountAdjacentAndTextBaselinesAlignedInBothDirections() {
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            for (subject in listOf("Short", "A long subject that must shrink before the thread count and date")) {
                val root = createAdapter().createAndBindView(
                    createMessageListItem(subject = subject, threadCount = 13, hasAttachments = true),
                ) as ViewGroup
                root.measureRow(widthDp = 240, direction = direction)
                val title = root.firstLineView
                val count = root.threadCountView
                val date = root.dateView
                val titleBounds = title.boundsIn(root)
                val countBounds = count.boundsIn(root)
                val dateBounds = date.boundsIn(root)
                val attachmentBounds = root.attachmentCountView.boundsIn(root)

                assertThat(title.baseline >= 0 && count.baseline >= 0 && date.baseline >= 0).isTrue()
                assertThat(titleBounds.top + title.baseline).isEqualTo(countBounds.top + count.baseline)
                assertThat(titleBounds.top + title.baseline).isEqualTo(dateBounds.top + date.baseline)
                if (direction == View.LAYOUT_DIRECTION_LTR) {
                    assertThat(countBounds.left - titleBounds.right).isEqualTo(dp(6))
                    assertThat(countBounds.right <= attachmentBounds.left).isTrue()
                    assertThat(attachmentBounds.right <= dateBounds.left).isTrue()
                } else {
                    assertThat(titleBounds.left - countBounds.right).isEqualTo(dp(6))
                    assertThat(dateBounds.right <= attachmentBounds.left).isTrue()
                    assertThat(attachmentBounds.right <= countBounds.left).isTrue()
                }
                assertThat(titleBounds.left >= 0 && dateBounds.left >= 0).isTrue()
                assertThat(titleBounds.right <= root.width && dateBounds.right <= root.width).isTrue()
            }
        }
    }

    @Test
    fun nativeActions_shouldExposeOneFullHeightTargetWithMirroredBounds() {
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            val root = createAdapter().createAndBindView() as ViewGroup
            root.measureRow(widthDp = 320, direction = direction)
            val avatar = root.contactPictureContainerView
            val star = root.starView
            val avatarBounds = avatar.boundsIn(root)
            val starBounds = star.boundsIn(root)

            assertThat(avatarBounds.width()).isEqualTo(dp(72))
            assertThat(starBounds.width()).isEqualTo(dp(48))
            for ((target, bounds) in listOf(avatar to avatarBounds, star to starBounds)) {
                assertThat(bounds.top).isEqualTo(0)
                assertThat(bounds.bottom).isEqualTo(root.height)
                assertThat(target.isClickable && target.isFocusable).isTrue()
                assertThat(target.contentDescription.isNullOrEmpty()).isEqualTo(false)
                assertThat(root.descendants().count { it.contentDescription == target.contentDescription }).isEqualTo(1)
            }
            if (direction == View.LAYOUT_DIRECTION_LTR) {
                assertThat(avatarBounds.left).isEqualTo(0)
                assertThat(starBounds.right).isEqualTo(root.width)
            } else {
                assertThat(starBounds.left).isEqualTo(0)
                assertThat(avatarBounds.right).isEqualTo(root.width)
            }
            assertThat(root.findViewById<View>(MessageListR.id.message_list_star_image).importantForAccessibility)
                .isEqualTo(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
            assertThat(root.findViewById<View>(MessageListR.id.message_list_avatar_graphic).importantForAccessibility)
                .isEqualTo(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeMultilinePreview_shouldGrowRowWithoutOverlappingHeaderOrActions() {
        for (fontScale in listOf(1f, 1.4f, 2f)) {
            val scaledContext = ContextThemeWrapper(activity, R.style.Theme_Legacy_Test).apply {
                applyOverrideConfiguration(Configuration(context.resources.configuration).apply { this.fontScale = fontScale })
            }
            for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
                val root = createAdapter(
                    fontSizes = createFontSizes(subject = LARGE, sender = LARGE, preview = LARGE, date = LARGE),
                    previewLines = 3,
                ).createAndBindView(
                    createMessageListItem(previewText = "Preview text that wraps across lines. ".repeat(8)),
                    rowContext = scaledContext,
                ) as ViewGroup
                root.measureRow(widthDp = 280, direction = direction)
                val header = root.firstLineView.boundsIn(root)
                val preview = root.secondLineView.boundsIn(root)
                val text = root.secondLineView
                val lastLine = minOf(text.layout.lineCount, text.maxLines) - 1
                val inkBottom = preview.top + text.totalPaddingTop - text.scrollY + text.layout.getLineBottom(lastLine)
                assertThat(inkBottom <= preview.bottom && inkBottom <= root.height).isTrue()
                val starGraphic = root.findViewById<View>(MessageListR.id.message_list_star_image).boundsIn(root)

                assertThat(root.secondLineView.maxLines).isEqualTo(3)
                assertThat(preview.top >= header.bottom).isTrue()
                assertThat(preview.height() > root.firstLineView.height).isTrue()
                assertThat(preview.bottom + dp(4) <= root.height).isTrue()
                assertThat(starGraphic.bottom <= root.height).isTrue()
                if (direction == View.LAYOUT_DIRECTION_LTR) {
                    assertThat(preview.right <= starGraphic.left).isTrue()
                } else {
                    assertThat(starGraphic.right <= preview.left).isTrue()
                }
            }
        }
    }

    @Test
    fun sameMessageRebind_shouldRetainViewsAndRefreshSelectionAndStar() {
        val adapter = createAdapter()
        val item = createMessageListItem()
        val root = adapter.createAndBindView(item) as ViewGroup
        val holder = root.tag as NativeMessageViewHolder
        val descendants = root.descendants().toList()
        val row = root.getChildAt(0)
        val background = row.background

        holder.bind(item.copy(isRead = true, isStarred = true, isAnswered = true, isForwarded = true, hasAttachments = true),
            isActive = true, isSelected = true, formattedReceivedAt = "12:34")

        assertThat(root.descendants().toList() == descendants).isTrue()
        assertThat(root.getChildAt(0) === row && row.background === background).isTrue()
        assertThat(row.isSelected && row.isActivated && root.starView.isSelected).isTrue()
        assertThat(root.contactPictureContainerView.contentDescription.toString())
            .isEqualTo(context.getString(MessageListR.string.swipe_action_deselect))
        assertThat(root.findViewById<View>(MessageListR.id.message_list_avatar_image).isGone).isTrue()
        val status = root.findViewById<ImageView>(MessageListR.id.message_list_status)
        assertTrue(status.isVisible)
        assertEquals(MessageListR.drawable.message_list_compare_arrows, shadowOf(status.drawable).createdFromResId)
        assertNull(root.firstLineView.contentDescription)
        assertThat(root.attachmentCountView).isVisible()

        holder.bind(item, isActive = false, isSelected = false, formattedReceivedAt = "12:34")
        assertTrue(status.isGone)
        assertThat(root.firstLineView.contentDescription).isEqualTo(
            context.getString(MessageListR.string.message_list_content_description_unread_prefix, root.firstLineView.text),
        )
        assertThat(root.attachmentCountView).isGone()
        assertFalse(row.isSelected || row.isActivated || root.starView.isSelected)
    }

    @Test
    fun identityRebind_shouldUseCurrentMessageForEveryAction() {
        val adapter = createAdapter()
        val first = createMessageListItem(uniqueId = 1, messageUid = "first")
        val second = first.copy(uniqueId = 2, messageUid = "second", subject = "Second", isStarred = true)
        val root = adapter.createAndBindView(first) as ViewGroup
        val holder = root.tag as NativeMessageViewHolder

        holder.bind(second, isActive = false, isSelected = false, formattedReceivedAt = "12:34")
        root.getChildAt(0).performClick()
        root.getChildAt(0).performLongClick()
        root.starView.performClick()

        verify(listItemListener).onMessageClicked(second)
        verify(listItemListener).onToggleMessageSelection(second)
        verify(listItemListener).onSetMessageStarred(second, false)
        assertThat(holder.uniqueId).isEqualTo(2L)
        assertThat(root.firstLineView.text.toString()).isEqualTo("Second")
    }

    @Test
    fun sameIdentityRebind_shouldUseLatestContentForCallbacksAndEncryptedPreview() {
        val adapter = createAdapter(previewLines = 1)
        val first = createMessageListItem(subject = "First", previewText = "private old preview")
        val second = first.copy(subject = "Updated", isMessageEncrypted = true)
        val root = adapter.createAndBindView(first) as ViewGroup
        val holder = root.tag as NativeMessageViewHolder

        holder.bind(second, isActive = false, isSelected = false, formattedReceivedAt = "12:34")
        root.getChildAt(0).performClick()

        verify(listItemListener).onMessageClicked(second)
        assertThat(root.secondLineView.text.toString().contains("private old preview")).isEqualTo(false)
        assertThat(root.secondLineView.text.toString().contains(context.getString(R.string.preview_encrypted))).isTrue()
    }

    @Test
    fun mutableFontsRebind_shouldRestoreDefaultAfterCustomSize() {
        val fonts = createFontSizes()
        val display = DisplaySettings()
        val settings = MessageListRowSettings(fonts, showAccountIndicator = false)
        assertTrue(settings.update(display))
        val adapter = MessageListAdapter(LayoutInflater.from(context), listItemListener,
            { settings.forGrouping(false) }, contactsPictureLoader) { "12:34" }
        val item = createMessageListItem()
        val root = adapter.createAndBindView(item) as ViewGroup
        val holder = root.tag as NativeMessageViewHolder
        val title = root.firstLineView

        fonts.messageListSubject = LARGE
        holder.bind(item, isActive = false, isSelected = false, formattedReceivedAt = "12:34")
        root.measureRow(320, View.LAYOUT_DIRECTION_RTL)
        assertThat(title.textSize).isEqualTo(22f)
        assertTrue(settings.update(display))
        adapter.onViewRecycled(holder)
        fonts.messageListSubject = FONT_DEFAULT
        holder.bind(item, isActive = false, isSelected = false, formattedReceivedAt = "12:34")
        root.measureRow(320, View.LAYOUT_DIRECTION_RTL)

        assertTrue(settings.update(display))
        assertFalse(settings.update(display))
        assertThat(root.firstLineView === title).isTrue()
        assertThat(title.textSize).isEqualTo(FIRST_LINE_DEFAULT_FONT_SIZE)
    }

    @Test
    fun recycle_shouldDisableCallbacksClearContentAndAllowRebind() {
        val adapter = createAdapter()
        val item = createMessageListItem()
        val root = adapter.createAndBindView(item) as ViewGroup
        val holder = root.tag as NativeMessageViewHolder
        val row = root.getChildAt(0)

        adapter.onViewRecycled(holder)
        row.performClick()
        row.performLongClick()
        root.starView.performClick()

        verifyNoInteractions(listItemListener)
        assertThat(holder.uniqueId).isEqualTo(-1L)
        assertThat(root.firstLineView.text.toString()).isEqualTo("")
        assertThat(root.secondLineView.text.toString()).isEqualTo("")
        holder.bind(item, isActive = false, isSelected = false, formattedReceivedAt = "12:34")
        assertThat(root.getChildAt(0) === row).isTrue()
        row.performClick()
        verify(listItemListener).onMessageClicked(item)
    }

    @Test
    fun recycledControlsMatchFreshRowAfterArtworkAndRoleChanges() {
        fun adapter() = createAdapter(previewLines = 2, showAccountIndicator = true)
        val first = createMessageListItem(uniqueId = 1, messageUid = "first", displayAddress = null)
        val next = createMessageListItem(
            uniqueId = 2, messageUid = "next", displayName = "New sender", previewText = "New preview",
            subject = "New subject with a long title for a narrow row",
            threadCount = 13, isRead = true, isStarred = true, isForwarded = true, hasAttachments = true,
        )
        val owner = adapter()
        val root = owner.createAndBindView(first) as ViewGroup
        val holder = root.tag as NativeMessageViewHolder
        val artwork = root.findViewById<View>(MessageListR.id.message_list_avatar_image)
        val controls = listOf(
            root.accountIndicatorView, root.findViewById<View>(MessageListR.id.message_list_status),
            root.firstLineView, root.threadCountView, root.attachmentCountView, root.dateView,
            root.secondLineView, root.findViewById<View>(MessageListR.id.message_list_star_image),
            root.contactPictureContainerView, root.starView, root.findViewById<View>(MessageListR.id.message_list_avatar_graphic),
        )
        owner.onViewRecycled(holder)
        root.contactPictureContainerView.performClick()
        root.starView.performClick()
        verifyNoInteractions(listItemListener)
        holder.bind(next, isActive = false, isSelected = false, formattedReceivedAt = "12:34")
        val fresh = adapter().createAndBindView(next) as ViewGroup
        assertNotSame(artwork, root.findViewById<View>(MessageListR.id.message_list_avatar_image))
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            root.measureRow(185, direction)
            fresh.measureRow(185, direction)
            for (control in controls) {
                assertSame(control, root.findViewById<View>(control.id))
                val expected = fresh.findViewById<View>(control.id)
                assertEquals(expected.visibility, control.visibility)
                assertEquals(expected.isSelected, control.isSelected)
                assertEquals(expected.isFocusable, control.isFocusable)
                assertEquals(expected.contentDescription?.toString(), control.contentDescription?.toString())
                if (expected.isVisible) assertEquals(expected.boundsIn(fresh), control.boundsIn(root))
                if (control is TextView) assertEquals((expected as TextView).text.toString(), control.text.toString())
            }
        }
        root.contactPictureContainerView.performClick()
        root.starView.performClick()
        verify(listItemListener).onToggleMessageSelection(next)
        verify(listItemListener).onSetMessageStarred(next, false)
    }

    @Test
    fun sameSenderRebind_shouldRetainImageAcrossStateAndIdentityChanges() {
        val adapter = createAdapter()
        val item = createMessageListItem()
        val root = adapter.createAndBindView(item) as ViewGroup
        val holder = root.tag as NativeMessageViewHolder
        val image = root.findViewById<View>(MessageListR.id.message_list_avatar_image)

        holder.bind(item.copy(isStarred = true), isActive = true, isSelected = false, formattedReceivedAt = "12:34")
        assertThat(root.findViewById<View>(MessageListR.id.message_list_avatar_image) === image).isTrue()
        holder.bind(item.copy(uniqueId = 2, messageUid = "next"), isActive = false, isSelected = false, formattedReceivedAt = "12:34")
        assertThat(root.findViewById<View>(MessageListR.id.message_list_avatar_image) === image).isTrue()
    }

    @Test
    @LooperMode(LooperMode.Mode.PAUSED)
    fun tappingAvatarAndStarFromTheRowNeverPreparesTheMessage() {
        val item = createMessageListItem()
        val root = createAdapter(showContactPicture = true).createAndBindView(item) as ViewGroup
        withAttachedRow(root) {
            // Dispatch through the holder root so real child hit-testing chooses the target.
            val looper = shadowOf(Looper.getMainLooper())
            for (target in listOf(root.contactPictureContainerView, root.starView)) {
                val bounds = target.boundsIn(root)
                val down = SystemClock.uptimeMillis()
                assertTrue(root.sendTouch(MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY(), down))
                looper.idleFor(ViewConfiguration.getTapTimeout().toLong(), TimeUnit.MILLISECONDS)
                assertTrue("Child did not own DOWN: ${target.contentDescription}", target.isPressed)
                assertTrue(root.sendTouch(MotionEvent.ACTION_UP, bounds.exactCenterX(), bounds.exactCenterY(), down))
                looper.idleFor(1, TimeUnit.MILLISECONDS)
            }
            verify(listItemListener).onToggleMessageSelection(item)
            verify(listItemListener).onSetMessageStarred(item, true)
            verify(listItemListener, never()).onMessageRowDown(item)
            verify(listItemListener, never()).onMessageClicked(item)
        }
    }

    @Test
    @LooperMode(LooperMode.Mode.PAUSED)
    fun rowDownPreparesBeforeClickAndMovingPastSlopRetiresOnlyThePrediction() {
        val item = createMessageListItem()
        var retired = 0
        org.mockito.kotlin.whenever(listItemListener.onMessageRowDown(item)).thenReturn({ retired++ })
        val root = createAdapter(showContactPicture = false).createAndBindView(item) as ViewGroup
        val row = root.getChildAt(0)
        withAttachedRow(root) {
            val down = SystemClock.uptimeMillis()
            assertTrue(row.sendTouch(MotionEvent.ACTION_DOWN, 100f, 20f, down))
            verify(listItemListener).onMessageRowDown(item)
            verify(listItemListener, never()).onMessageClicked(item)
            val slop = ViewConfiguration.get(row.context).scaledTouchSlop
            row.sendTouch(MotionEvent.ACTION_MOVE, 101f + slop, 20f, down)
            assertThat(retired).isEqualTo(1)
            row.sendTouch(MotionEvent.ACTION_CANCEL, 101f + slop, 20f, down)
            assertThat(retired).isEqualTo(1)
            val fresh = beginRowPress(row)
            assertTrue(row.sendTouch(MotionEvent.ACTION_UP, 100f, 20f, fresh))
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.MILLISECONDS)
            verify(listItemListener).onMessageClicked(item)
            verify(listItemListener, never()).onToggleMessageSelection(item)
        }
    }

    @Test
    @LooperMode(LooperMode.Mode.PAUSED)
    fun identityRebindDuringPress_shouldConsumeOldUpWithoutAction() {
        val adapter = createAdapter(showContactPicture = false)
        val first = createMessageListItem(uniqueId = 1, messageUid = "first")
        val second = first.copy(uniqueId = 2, messageUid = "second")
        val root = adapter.createAndBindView(first) as ViewGroup
        val holder = root.tag as NativeMessageViewHolder
        val row = root.getChildAt(0)
        var retired = 0
        org.mockito.kotlin.whenever(listItemListener.onMessageRowDown(first)).thenReturn({ retired++ })
        org.mockito.kotlin.whenever(listItemListener.onMessageRowDown(second)).thenReturn({ retired++ })
        withAttachedRow(root) {
            val oldDown = beginRowPress(row)
            holder.bind(second, false, false, formattedReceivedAt = "12:34")
            shadowOf(Looper.getMainLooper()).idleFor(
                ViewConfiguration.getLongPressTimeout().toLong() + 1, TimeUnit.MILLISECONDS,
            )
            assertTrue(row.sendTouch(MotionEvent.ACTION_UP, 100f, 20f, oldDown))
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.MILLISECONDS)
            assertFalse(row.isPressed)
            verify(listItemListener).onMessageRowDown(first)
            assertThat(retired).isEqualTo(1)
            org.mockito.kotlin.verifyNoMoreInteractions(listItemListener)
            // Positive control: the same attached row still admits a new long press.
            val freshDown = beginRowPress(row)
            shadowOf(Looper.getMainLooper()).idleFor(
                ViewConfiguration.getLongPressTimeout().toLong() + 1, TimeUnit.MILLISECONDS,
            )
            verify(listItemListener).onToggleMessageSelection(second)
            assertThat(retired).isEqualTo(2)
            row.sendTouch(MotionEvent.ACTION_CANCEL, 100f, 20f, freshDown)
        }
    }

    @Test
    @LooperMode(LooperMode.Mode.PAUSED)
    fun sameIdentityRebindDuringPress_shouldRetainPressedFeedback() {
        val adapter = createAdapter(showContactPicture = false)
        val item = createMessageListItem()
        val latest = item.copy(isStarred = true)
        val root = adapter.createAndBindView(item) as ViewGroup
        val holder = root.tag as NativeMessageViewHolder
        val row = root.getChildAt(0)
        withAttachedRow(root) {
            var retired = 0
            org.mockito.kotlin.whenever(listItemListener.onMessageRowDown(item)).thenReturn({ retired++ })
            val down = beginRowPress(row)
            holder.bind(latest, false, false, formattedReceivedAt = "12:34")
            assertThat(retired).isEqualTo(0)
            assertTrue(row.isPressed)
            assertTrue(row.sendTouch(MotionEvent.ACTION_UP, 100f, 20f, down))
            // The rebind schedules layout. Let that frame and its posted click run.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            verify(listItemListener).onMessageClicked(latest)
            assertThat(retired).isEqualTo(1)
        }
    }

    @Test
    @LooperMode(LooperMode.Mode.PAUSED)
    fun heldActivationFollowsMailboxIdentityNotJustTheStableId() {
        // Keep both holders on the same real window; per-mode closures return the correct committed grouping.
        val first = createMessageListItem(uniqueId = 37, databaseId = 21, messageUid = "unchanged",
            threadRoot = 15, displayAddress = null).copy(uidValidity = 7)
        val window = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val cases = listOf(false, true).map { grouped ->
            val adapter = createAdapter(showContactPicture = false, showingThreadedList = grouped)
            val root = adapter.createAndBindView(first) as ViewGroup
            window.addView(root)
            Triple(grouped, root, root.tag as NativeMessageViewHolder)
        }
        withAttachedRow(window) {
            for ((grouped, root, holder) in cases) {
                val row = root.getChildAt(0)
                root.measureRow(320, View.LAYOUT_DIRECTION_LTR)
                assertTrue(row.requestFocus())
                fun held(next: MessageListItem, survives: Boolean) {
                    org.mockito.kotlin.clearInvocations(listItemListener)
                    holder.bind(first, false, false, formattedReceivedAt = "12:34")
                    val down = SystemClock.uptimeMillis()
                    fun key(action: Int) = KeyEvent(down, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_DPAD_CENTER, 0)
                    assertTrue(root.dispatchKeyEvent(key(KeyEvent.ACTION_DOWN)))
                    assertTrue(row.isPressed)
                    holder.bind(next, false, false, formattedReceivedAt = "12:34")
                    assertThat(row.isPressed).isEqualTo(survives)
                    assertTrue(root.dispatchKeyEvent(key(KeyEvent.ACTION_UP)))
                    shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS)
                    if (survives) verify(listItemListener).onMessageClicked(next) else verifyNoInteractions(listItemListener)
                }
                held(first.copy(uidValidity = 8), false)
                held(first.copy(databaseId = 22), false)
                held(first.copy(threadRoot = 16), !grouped)
                held(first.copy(subject = "Updated"), true)
            }
        }
    }

    @Test
    @LooperMode(LooperMode.Mode.PAUSED)
    fun folderRebindDuringKeyWithSameUidAndStableId_shouldRequireFreshActivation() {
        val adapter = createAdapter(showContactPicture = false)
        val first = createMessageListItem(uniqueId = 1, messageUid = "first")
        val second = first.copy(folderId = first.folderId + 1)
        val root = adapter.createAndBindView(first) as ViewGroup
        val holder = root.tag as NativeMessageViewHolder
        val row = root.getChildAt(0)
        withAttachedRow(root) {
            assertTrue(row.requestFocus())
            assertTrue(row.hasFocus())
            val down = SystemClock.uptimeMillis()
            fun key(action: Int, code: Int, repeat: Int = 0, start: Long = down) =
                KeyEvent(start, SystemClock.uptimeMillis(), action, code, repeat)
            assertTrue(row.dispatchKeyEvent(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
            assertTrue(row.isPressed)
            holder.bind(second, false, false, formattedReceivedAt = "12:34")
            // Unrelated host keys must continue through the normal parent dispatch path.
            assertFalse(row.dispatchKeyEvent(key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
            assertFalse(row.dispatchKeyEvent(key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP)))
            assertTrue(row.dispatchKeyEvent(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, repeat = 1)))
            assertTrue(row.dispatchKeyEvent(key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER)))
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.MILLISECONDS)
            verifyNoInteractions(listItemListener)
            val fresh = SystemClock.uptimeMillis()
            assertTrue(row.dispatchKeyEvent(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, start = fresh)))
            assertTrue(row.isPressed)
            assertTrue(row.dispatchKeyEvent(key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, start = fresh)))
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.MILLISECONDS)
            verify(listItemListener).onMessageClicked(second)
        }
    }

    @Test
    fun retainedRebindRewritesRoleAndClearedTextWithoutReplacingNativeTargets() {
        val base = MessageListPreferences(true, true, false, 1, DATE_TIME_FORMAT)
        val authored = MessageItemUi("Fixture sender", "Fixture subject", "Fixture excerpt", "12:34", 3)
        val colors = context.nativeSemanticPalette()
        val projection = inboxRowProjection()
        fun project(options: MessageListPreferences, read: Boolean) = projection.project(
            options.inboxRowFlags(read, authored.subject, authored.excerpt), authored.threadCount, options.excerptLines,
        )
        val row = NativeMessageItemView(context, authored, base, null, {}, {}, {}, {},
            initialColors = colors, initialPlan = project(base, false), projection = projection)
        val title = row.findViewById<TextView>(MessageListR.id.message_list_first_line)
        val preview = row.findViewById<TextView>(MessageListR.id.message_list_second_line)
        val date = row.findViewById<TextView>(MessageListR.id.message_list_date)
        val star = row.findViewById<View>(MessageListR.id.message_list_star)
        assertEquals(authored.subject, title.text.toString())
        assertEquals(
            context.getString(MessageListR.string.message_list_content_description_unread_prefix, authored.subject),
            title.contentDescription?.toString(),
        )
        val senderFirst = base.copy(senderAboveSubject = true)
        row.bindProjected(authored, senderFirst, null, colors, project(senderFirst, true))
        assertEquals(authored.sender.toString(), title.text.toString())
        assertNull(title.contentDescription)
        assertTrue(preview.text.toString().startsWith(authored.subject))
        assertSame(star, row.findViewById<View>(MessageListR.id.message_list_star))
        row.unbind()
        assertEquals("", title.text.toString())
        assertNull(title.contentDescription)
        assertEquals("", preview.text.toString())
        assertEquals("", date.text.toString())
        row.bindProjected(authored, senderFirst, null, colors, project(senderFirst, true))
        assertEquals(authored.sender.toString(), title.text.toString())
        assertNull(title.contentDescription)
        assertTrue(preview.text.toString().startsWith(authored.subject))
        assertEquals(authored.formattedReceivedAt, date.text.toString())
        assertSame(title, row.findViewById<View>(MessageListR.id.message_list_first_line))
    }

    @Test
    @LooperMode(LooperMode.Mode.PAUSED)
    fun retainedImage_shouldReuseReplaceClearAndRestartRealGlideRequests() {
        // In-memory models exercise real Glide ownership without contacts, a URI or network.
        val firstBitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val nextBitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val prefs = MessageListPreferences(true, true, false, 1, DATE_TIME_FORMAT)
        val first = MessageItemUi(
            sender = "Synthetic", avatar = Avatar.ImageRequest(firstBitmap),
            subject = "Subject", excerpt = "Preview", formattedReceivedAt = "12:34",
        )
        val projection = inboxRowProjection()
        fun plan(state: MessageItemUi, preferences: MessageListPreferences, extra: Int = 0) =
            projection.project(preferences.inboxRowFlags(false, state.subject, state.excerpt) or extra,
                state.threadCount, preferences.excerptLines)
        val row = NativeMessageItemView(context, first, prefs, null, {}, {}, {}, {},
            initialColors = context.nativeSemanticPalette(), initialPlan = plan(first, prefs), projection = projection,
        )
        fun bind(state: MessageItemUi, preferences: MessageListPreferences = prefs, extra: Int = 0) {
            row.bindProjected(state, preferences, null, context.nativeSemanticPalette(), plan(state, preferences, extra))
        }
        val root = FrameLayout(context).apply { addView(row) }
        withAttachedRow(root) {
            val image = row.findViewById<ImageView>(MessageListR.id.message_list_avatar_image)
            assertTrue(image.isAttachedToWindow)
            val target = DrawableImageViewTarget(image)
            val original = requireNotNull(target.request)
            bind(first, extra = NativeInboxRow.STARRED)
            assertSame(original, target.request)
            assertFalse(original.isCleared)
            val next = first.copy(avatar = Avatar.ImageRequest(nextBitmap))
            bind(next)
            val replacement = requireNotNull(target.request)
            assertNotSame(original, replacement)
            assertTrue(original.isCleared)
            // A cleared equal-model request must retry; only running/completed work is reusable.
            replacement.clear()
            bind(next)
            val retry = requireNotNull(target.request)
            assertNotSame(replacement, retry)
            assertFalse(retry.isCleared)
            bind(next, extra = NativeInboxRow.SELECTED)
            assertTrue(retry.isCleared)
            assertNull(target.request)
            bind(next)
            val resumed = requireNotNull(target.request)
            bind(next, prefs.copy(showMessageAvatar = false))
            assertTrue(resumed.isCleared)
            assertNull(target.request)
            bind(next)
            val beforeRecycle = requireNotNull(target.request)
            row.unbind()
            assertTrue(beforeRecycle.isCleared)
            assertNull(target.request)
            context.setTheme(androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
            row.dispatchConfigurationChanged(Configuration(context.resources.configuration))
            root.removeView(row)
            root.addView(row)
            assertSame(image, row.findViewById<ImageView>(MessageListR.id.message_list_avatar_image))
            assertNull(target.request)
            bind(first)
            val beforeDetach = requireNotNull(target.request)
            root.removeView(row)
            assertFalse(image.isAttachedToWindow)
            assertTrue(beforeDetach.isCleared)
            assertNull(target.request)
            root.addView(row)
            assertTrue(image.isAttachedToWindow)
            assertNotSame(beforeDetach, requireNotNull(target.request))
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun selectedAvatarDiscRestoresSharedGrainWithoutReplacingItsFrame() {
        val adapter = createAdapter(showContactPicture = true)
        // No image request is needed for the selected check-disc test.
        val item = createMessageListItem(uniqueId = 8, displayAddress = null)
        adapter.replaceRows(item)
        val holder = adapter.onCreateViewHolder(LinearLayout(context), 0)
        adapter.onBindViewHolder(holder, 0)
        val row = (holder.itemView as ViewGroup).getChildAt(0) as NativeMessageItemView
        val avatar = row.findViewById<View>(MessageListR.id.message_list_avatar_graphic)
        val check = avatar.findViewById<View>(MessageListR.id.message_list_selected)
        val background = avatar.background

        prepareAvatarGrain()
        adapter.selectMessage(item)
        adapter.onBindViewHolder(holder, 0)
        val selected = avatarPixels(avatar)
        assertThat(check.visibility).isEqualTo(View.VISIBLE)
        assertThat(selected.first()).isEqualTo(Color.TRANSPARENT)
        val blankTop = (8..14).flatMap { y -> (16..31).map { x -> selected[y * 48 + x] } }
        assertTrue("Selected check disc must visibly carry shared grain", blankTop.toSet().size > 1)
        assertTrue(blankTop.all { Color.alpha(it) == 255 })

        adapter.deselectMessage(item)
        adapter.onBindViewHolder(holder, 0)
        assertThat(check.visibility).isEqualTo(View.GONE)
        adapter.selectMessage(item)
        adapter.onBindViewHolder(holder, 0)
        assertSame(avatar, row.findViewById<View>(MessageListR.id.message_list_avatar_graphic))
        assertSame(background, avatar.background)
        assertSame(check, avatar.findViewById<View>(MessageListR.id.message_list_selected))
        assertTrue("Reselecting must restore exact check disc pixels", selected.contentEquals(avatarPixels(avatar)))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @LooperMode(LooperMode.Mode.PAUSED)
    fun adapterContactPhotoKeepsCenterCropAndCircularPixels() {
        val item = createMessageListItem(uniqueId = 8)
        val address = requireNotNull(item.displayAddress)
        val centerColor = Color.rgb(35, 84, 135)
        val bitmap = Bitmap.createBitmap(120, 60, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.MAGENTA)
            drawRect(30f, 0f, 90f, 60f, android.graphics.Paint().apply { color = centerColor })
        }
        val edgeProbes = listOf(24 * 48 + 6, 24 * 48 + 41)
        val stretched = avatarPixels(ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setImageBitmap(bitmap)
        })
        for (probe in edgeProbes) assertThat(stretched[probe]).isEqualTo(Color.MAGENTA)
        val backgroundColors = intArrayOf(Color.BLUE)
        val model = ContactImage(false, ContactLetterBitmapCreator(ContactLetterExtractor(), backgroundColors), address)
        whenever(contactsPictureLoader.contactImageModel(address)).thenReturn(model)
        val photos = mock<ContactPhotoLoader>()
        whenever(photos.loadContactPhoto(address.address)).thenReturn(bitmap)
        // This suite uses EmptyApplication. Glide discovers the production module lazily
        // and resolves both factories through Koin before it can service the real request.
        Glide.tearDown()
        startKoin {
            modules(module {
                single { ContactImageBitmapDecoderFactory(photos) }
            })
        }
        try {
            val glide = Glide.get(context.applicationContext)
            assertTrue("Production Glide registry must handle the contact model", glide.registry.getModelLoaders(model).isNotEmpty())
            val adapter = createAdapter(showContactPicture = true)
            val root = adapter.createAndBindView(item) as ViewGroup
            withAttachedRow(root) {
                val avatar = root.findViewById<View>(MessageListR.id.message_list_avatar_graphic)
                val image = avatar.findViewById<ImageView>(MessageListR.id.message_list_avatar_image)
                val manager = Glide.with(image)
                manager.resumeRequests()
                try {
                    // The real holder's image request starts on attachment. Establish its size
                    // while advancing the paused host's next pre-draw delivery.
                    image.layoutParams = FrameLayout.LayoutParams(48, 48)
                    avatarPixels(avatar)
                    val exact = View.MeasureSpec.makeMeasureSpec(48, View.MeasureSpec.EXACTLY)
                    image.measure(exact, exact)
                    image.layout(0, 0, 48, 48)
                    val deadline = System.nanoTime() + 5_000_000_000L
                    while (image.drawable == null && System.nanoTime() < deadline) {
                        shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
                        image.viewTreeObserver.dispatchOnPreDraw()
                        if (image.drawable == null) Thread.sleep(10)
                    }
                    assertTrue("Real list request must deliver a contact photo", image.drawable != null)
                    val pixels = avatarPixels(avatar)
                    assertThat(pixels.first()).isEqualTo(Color.TRANSPARENT)
                    for (probe in edgeProbes) assertThat(pixels[probe]).isEqualTo(centerColor)
                    for (y in 15..32) for (x in 12..35) {
                        assertThat(pixels[y * 48 + x]).isEqualTo(centerColor)
                    }
                    verify(photos).loadContactPhoto(address.address)
                } finally {
                    manager.clear(image)
                }
            }
        } finally {
            Glide.tearDown()
            stopKoin()
        }
    }

    private fun avatarPixels(avatar: View): IntArray {
        val size = 48
        val exact = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
        avatar.measure(exact, exact)
        avatar.layout(0, 0, size, size)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            avatar.draw(Canvas(bitmap))
            return IntArray(size * size).also { bitmap.getPixels(it, 0, size, 0, 0, size, size) }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun lightSelectedUnreadRowPaintsADistinctBackgroundAndRestoresTheUnreadTint() {
        val rowContext = ContextThemeWrapper(activity, ThemeR.style.Theme2_Main_Light)
        assertFalse(rowContext.nativeThemeIsDark())
        val colors = rowContext.nativeSemanticPalette()
        val unread = createMessageListItem(uniqueId = 8, messageUid = "unread", isRead = false)
        val adapter = createAdapter(showContactPicture = false)
        adapter.replaceRows(unread)
        val holder = adapter.onCreateViewHolder(LinearLayout(rowContext), 0)
        adapter.onBindViewHolder(holder, 0)
        val row = (holder.itemView as ViewGroup).getChildAt(0) as NativeMessageItemView
        assertFalse(row.context.nativeThemeIsDark())
        val ripple = row.background as RippleDrawable
        val initialUnread = messageListBackgroundPixels(ripple)

        adapter.selectMessage(unread)
        adapter.onBindViewHolder(holder, 0)
        val selected = messageListBackgroundPixels(row.background)
        assertTrue(row.isSelected)
        assertSame(ripple, row.background)
        assertTrue("Selection must have a different persistent background from an unread row",
            !initialUnread.contentEquals(selected))
        prepareAvatarGrain()
        val grainedSelection = messageListBackgroundPixels(row.background)
        assertTrue("Light selection must remain opaque and show grain", grainedSelection.all { Color.alpha(it) == 255 } &&
            grainedSelection.any { it != grainedSelection.first() })

        adapter.deselectMessage(unread)
        adapter.onBindViewHolder(holder, 0)
        assertFalse(row.isSelected)
        assertSame(ripple, row.background)
        val grainedUnread = messageListBackgroundPixels(row.background)
        assertGrainedMessageListFill("Light unread tint", grainedUnread, colors.surfaceContainerHigh)
        assertTrue("Selection must differ even after both states have drawn grain", !grainedUnread.contentEquals(grainedSelection))
        adapter.selectMessage(unread)
        adapter.onBindViewHolder(holder, 0)
        adapter.deselectMessage(unread)
        adapter.onBindViewHolder(holder, 0)
        assertTrue("Deselection must restore the exact unread tint and grain",
            grainedUnread.contentEquals(messageListBackgroundPixels(row.background)))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun readRowsRevealThePageWithoutLeavingGrainFromARecycledUnreadRow() {
        val unread = createMessageListItem(uniqueId = 9, messageUid = "unread", displayName = "Morgan Lee",
            subject = "Meeting notes", previewText = "Here are the notes from today.")
        val read = unread.copy(uniqueId = 8, messageUid = "read", isRead = true)
        for ((theme, dark) in listOf(ThemeR.style.Theme2_Main_Light to false, ThemeR.style.Theme2_Main_Dark to true)) {
            val rowContext = ContextThemeWrapper(activity, theme)
            val adapter = createAdapter(showContactPicture = false)
            adapter.replaceRows(unread, read)
            val holder = adapter.onCreateViewHolder(LinearLayout(rowContext), 0)
            adapter.onBindViewHolder(holder, 0)
            val row = (holder.itemView as ViewGroup).getChildAt(0) as NativeMessageItemView
            assertThat(row.context.nativeThemeIsDark()).isEqualTo(dark)
            val ripple = row.background as RippleDrawable
            val colors = row.context.nativeSemanticPalette()
            adapter.onBindViewHolder(holder, 1)
            assertSame(ripple, row.background)
            assertTrue("Read row must expose the page and leave no stale grain in dark=$dark",
                messageListBackgroundPixels(row.background).all { it == Color.TRANSPARENT })

            prepareAvatarGrain()
            adapter.onBindViewHolder(holder, 0)
            val firstUnread = messageListBackgroundPixels(row.background)
            assertGrainedMessageListFill("Unread tint in dark=$dark", firstUnread, colors.surfaceContainerHigh)
            adapter.onBindViewHolder(holder, 1)
            assertTrue("Read must stay transparent after a grained unread row in dark=$dark",
                messageListBackgroundPixels(row.background).all { it == Color.TRANSPARENT })
            val directory = System.getProperty("mail.row.captureDir")
            if (directory != null) {
                val pair = LinearLayout(rowContext).apply { orientation = LinearLayout.VERTICAL }
                val unreadHolder = adapter.onCreateViewHolder(pair, 0)
                adapter.onBindViewHolder(unreadHolder, 0)
                pair.addView(unreadHolder.itemView)
                pair.addView(holder.itemView)
                pair.background = rowContext.nativePageBackground(dark)
                val width = (360 * pair.resources.displayMetrics.density).toInt()
                pair.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                pair.layout(0, 0, width, pair.measuredHeight)
                val bitmap = Bitmap.createBitmap(width, pair.height, Bitmap.Config.ARGB_8888)
                try {
                    pair.draw(Canvas(bitmap))
                    val path = java.io.File(directory, if (dark) "unread-read-dark.png" else "unread-read-light.png")
                    path.parentFile?.mkdirs()
                    path.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally {
                    bitmap.recycle()
                }
            }
            adapter.onBindViewHolder(holder, 0)
            assertSame(ripple, row.background)
            assertTrue("Rebinding the unread row must restore its original grain and tint",
                firstUnread.contentEquals(messageListBackgroundPixels(row.background)))
        }
    }

    private fun messageListBackgroundPixels(background: Drawable): IntArray {
        val image = Bitmap.createBitmap(128, 48, Bitmap.Config.ARGB_8888)
        val previousBounds = Rect(background.bounds)
        try {
            background.setBounds(0, 0, image.width, image.height)
            background.draw(Canvas(image))
            return IntArray(image.width * image.height).also {
                image.getPixels(it, 0, image.width, 0, 0, image.width, image.height)
            }
        } finally {
            background.bounds = previousBounds
            image.recycle()
        }
    }

    private fun assertGrainedMessageListFill(label: String, pixels: IntArray, expected: Int) {
        assertTrue("$label must be opaque", pixels.all { Color.alpha(it) == 255 })
        assertTrue("$label must visibly carry grain", pixels.any { it != pixels.first() })
        assertTrue("$label must retain its fill under the grain", pixels.all {
            kotlin.math.abs(Color.red(it) - Color.red(expected)) <= 18 &&
                kotlin.math.abs(Color.green(it) - Color.green(expected)) <= 18 &&
                kotlin.math.abs(Color.blue(it) - Color.blue(expected)) <= 18
        })
    }

    @Test
    @LooperMode(LooperMode.Mode.PAUSED)
    fun paletteConfigurationDuringPress_shouldRetainRowStateAccountColorAndCallback() {
        val adapter = createAdapter(showAccountIndicator = true, showContactPicture = false)
        val item = createMessageListItem().copy(isRead = false)
        val root = adapter.createAndBindView(item) as ViewGroup
        val row = root.getChildAt(0) as NativeMessageItemView
        val retainedBackground = row.background
        val retainedLabel = row.firstLineView
        val description = retainedLabel.contentDescription
        val accountColor = (root.accountIndicatorView.background as ColorDrawable).color
        withAttachedRow(root) {
            val down = beginRowPress(row)
            context.setTheme(androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
            row.dispatchConfigurationChanged(Configuration(context.resources.configuration))
            assertSame(retainedBackground, row.background)
            assertSame(retainedLabel, row.firstLineView)
            assertThat(row.firstLineView.contentDescription).isEqualTo(description)
            assertThat((root.accountIndicatorView.background as ColorDrawable).color).isEqualTo(accountColor)
            assertThat((row.background as RippleDrawable).numberOfLayers).isEqualTo(2)
            assertTrue(row.isPressed)
            assertTrue(row.sendTouch(MotionEvent.ACTION_UP, 100f, 20f, down))
            // The rebind schedules layout. Let that frame and its posted click run.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            verify(listItemListener).onMessageClicked(item)
        }
    }

    @Test
    fun resolvingTheSameWindowPaletteLeavesCommittedRowsAlone() {
        val adapter = createAdapter()
        adapter.replaceRows(createMessageListItem())
        val dark = context.nativeThemeIsDark()
        adapter.bindWindowPalette(context, context.nativeSemanticPalette(dark), dark)
        var changedRows = 0
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int) { changedRows += itemCount }
        })
        adapter.bindWindowPalette(context, context.nativeSemanticPalette(dark), dark)
        assertThat(changedRows).isEqualTo(0)
        adapter.bindWindowPalette(context, context.nativeSemanticPalette(!dark), !dark)
        assertThat(changedRows).isEqualTo(1)
    }

    @Test
    fun changingOnlyTheStarRetainsTheStyledTitleAndPreviewBuffers() {
        val adapter = createAdapter(showContactPicture = false, senderAboveSubject = true, previewLines = 2)
        val sender = SpannableString("Ada").apply {
            setSpan(ForegroundColorSpan(Color.BLUE), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val item = createMessageListItem(displayName = sender, subject = "Notes", previewText = "A preview")
        adapter.replaceRows(item)
        val holder = adapter.onCreateViewHolder(LinearLayout(context), 0)
        adapter.onBindViewHolder(holder, 0)
        val row = holder.itemView
        val title = row.firstLineView.text
        val preview = row.secondLineView.text
        adapter.replaceRows(item.copy(isStarred = true))
        adapter.onBindViewHolder(holder, 0)
        assertTrue(row.starView.isSelected)
        assertSame(title, row.firstLineView.text)
        assertSame(preview, row.secondLineView.text)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun sameMessageSameSenderTextReshapesAfterSpanChanges() {
        val adapter = createAdapter(showContactPicture = false, senderAboveSubject = true)
        val item = createMessageListItem(isRead = true)
        val root = adapter.createAndBindView(item) as ViewGroup
        val holder = root.tag as NativeMessageViewHolder
        val title = root.firstLineView
        val initialSize = title.textSize
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            for ((index, size) in listOf(1, 1, 64, 64, 1).withIndex()) {
                val sender = SpannableString("MMMMMM").apply {
                    setSpan(AbsoluteSizeSpan(dp(size)), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                holder.bind(item.copy(displayName = sender, isStarred = index % 2 == 0), false, false, "12:34")
                root.measureRow(155, direction)
                assertSame(title, root.firstLineView)
                assertThat(title.textSize).isEqualTo(initialSize)
                assertThat(root.dateView.maxLines).isEqualTo(if (size == 1) 1 else Int.MAX_VALUE)
            }
        }
    }

    @Test
    fun retainedRowResizingMatchesFreshLayoutInBothDirections() {
        assertThat(NativeInboxRow.isAvailable()).isTrue()
        val local = ContextThemeWrapper(activity, R.style.Theme_Legacy_Test).apply {
            applyOverrideConfiguration(Configuration(context.resources.configuration))
        }
        val item = createMessageListItem(
            subject = "A long subject whose title must leave sufficient space for the thread count and the date",
            threadCount = 13, hasAttachments = true, isRead = false,
        )
        fun bound(): ViewGroup = createAdapter().apply {
            bindWindowPalette(local, local.nativeSemanticPalette())
        }.createAndBindView(item, rowContext = local) as ViewGroup
        fun geometry(row: ViewGroup) = listOf(row.firstLineView, row.threadCountView, row.dateView,
            row.attachmentCountView, row.secondLineView).map { it.boundsIn(row) }
        val retained = bound()
        val original = Configuration(local.resources.configuration)
        try {
            for (scale in listOf(original.fontScale, 1.6f)) {
                val config = Configuration(original).apply { fontScale = scale }
                @Suppress("DEPRECATION")
                local.resources.updateConfiguration(config, local.resources.displayMetrics)
                retained.dispatchConfigurationChanged(config)
                for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
                    for (width in listOf(321, 185, 321)) {
                        retained.measureRow(width, direction)
                        val fresh = bound()
                        fresh.measureRow(width, direction)
                        assertThat(geometry(retained)).isEqualTo(geometry(fresh))
                        val expectedDateLines = if (width == 185) Int.MAX_VALUE else 1
                        assertThat(retained.dateView.maxLines).isEqualTo(expectedDateLines)
                        assertThat(fresh.dateView.maxLines).isEqualTo(expectedDateLines)
                        assertThat(retained.firstLineView.text.toString()).isEqualTo(fresh.firstLineView.text.toString())
                        assertThat(retained.firstLineView.textSize).isEqualTo(fresh.firstLineView.textSize)
                    }
                }
            }
        } finally {
            @Suppress("DEPRECATION")
            local.resources.updateConfiguration(original, local.resources.displayMetrics)
        }
    }

    @Test
    @LooperMode(LooperMode.Mode.PAUSED)
    fun keyboardReturnFocusRequiresTheSameMessageAfterRowRebind() {
        val adapter = createAdapter(showContactPicture = false)
        val origin = createMessageListItem(uniqueId = 1, messageUid = "origin")
        val root = adapter.createAndBindView(origin) as ViewGroup
        val holder = root.tag as NativeMessageViewHolder
        val row = root.getChildAt(0)
        val fallback = View(context).apply { isFocusableInTouchMode = true }
        root.addView(fallback, 1, 1)
        withAttachedRow(root) {
            assertTrue(fallback.requestFocus())
            holder.bind(origin.copy(messageUid = "replacement"), false, false, formattedReceivedAt = "12:34")
            assertFalse(holder.restoreKeyboardFocus(origin.messageReference))
            assertTrue(fallback.hasFocus())

            holder.bind(origin.copy(uniqueId = 2, isRead = true), false, false, formattedReceivedAt = "12:34")
            assertTrue(holder.restoreKeyboardFocus(origin.messageReference))
            assertTrue(row.hasFocus())
        }
    }

    @Test
    @LooperMode(LooperMode.Mode.PAUSED)
    fun recycledRow_shouldStayEmptyAcrossPaletteRefreshAndReattachUntilRebound() {
        val adapter = createAdapter(showContactPicture = false)
        val first = createMessageListItem()
        val root = adapter.createAndBindView(first) as ViewGroup
        val holder = root.tag as NativeMessageViewHolder
        val row = root.getChildAt(0) as NativeMessageItemView
        withAttachedRow(root) {
            adapter.onViewRecycled(holder)
            context.setTheme(androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
            row.dispatchConfigurationChanged(Configuration(context.resources.configuration))
            root.removeView(row)
            root.addView(row)
            for (label in listOf(row.firstLineView, row.secondLineView, row.dateView, row.threadCountView)) {
                assertTrue(label.text.isEmpty())
                assertNull(label.contentDescription)
            }
            row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)
            verifyNoInteractions(listItemListener)
            val next = first.copy(folderId = first.folderId + 1)
            holder.bind(next, false, false, formattedReceivedAt = "12:34")
            row.dispatchConfigurationChanged(Configuration(context.resources.configuration))
            assertTrue(row.firstLineView.text.isNotEmpty())
            assertTrue(row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
            verify(listItemListener).onMessageClicked(next)
        }
    }

    private fun withAttachedRow(root: ViewGroup, block: () -> Unit) {
        activity.setTheme(R.style.Theme_Legacy_Test)
        activity.setContentView(root)
        activityController.start().resume().visible()
        val looper = shadowOf(Looper.getMainLooper()) as ShadowPausedLooper
        val previousFrameDelay = ShadowChoreographer.getFrameDelay()
        val previouslyPaused = ShadowChoreographer.isPaused()
        try {
            repeat(32) { if (!root.isAttachedToWindow) looper.runOneTask() }
            assertTrue(root.isAttachedToWindow)
            activityController.windowFocusChanged(true)
            repeat(32) { if (!root.hasWindowFocus()) looper.runOneTask() }
            assertTrue(root.hasWindowFocus())
            // A palette transition requests another frame until frame time advances.
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            ShadowChoreographer.setPaused(true)
            root.measureRow(320, View.LAYOUT_DIRECTION_LTR)
            block()
        } finally {
            try {
                activity.setContentView(View(activity))
                activityController.pause().stop().destroy()
            } finally {
                ShadowChoreographer.setFrameDelay(previousFrameDelay)
                ShadowChoreographer.setPaused(previouslyPaused)
            }
        }
    }

    private fun beginRowPress(row: View): Long {
        val down = SystemClock.uptimeMillis()
        assertTrue(row.sendTouch(MotionEvent.ACTION_DOWN, 100f, 20f, down))
        shadowOf(Looper.getMainLooper()).idleFor(ViewConfiguration.getTapTimeout().toLong(), TimeUnit.MILLISECONDS)
        assertTrue(row.isPressed)
        return down
    }

    private fun View.sendTouch(action: Int, x: Float, y: Float, downTime: Long): Boolean {
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
        return try { dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun ViewGroup.measureRow(widthDp: Int, direction: Int) {
        layoutDirection = direction
        measure(
            View.MeasureSpec.makeMeasureSpec(dp(widthDp), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun View.boundsIn(root: ViewGroup): Rect = Rect().also {
        getDrawingRect(it)
        root.offsetDescendantRectToMyCoords(this, it)
    }

    private fun ViewGroup.descendants(): Sequence<View> = sequence {
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            yield(child)
            if (child is ViewGroup) yieldAll(child.descendants())
        }
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density + 0.5f).toInt()

    fun createFontSizes(
        subject: Int = FONT_DEFAULT,
        sender: Int = FONT_DEFAULT,
        preview: Int = FONT_DEFAULT,
        date: Int = FONT_DEFAULT,
    ): FontSizes {
        return FontSizes().apply {
            messageListSubject = subject
            messageListSender = sender
            messageListPreview = preview
            messageListDate = date
        }
    }

    private fun MessageListAdapter.replaceRows(vararg items: MessageListViewItem) {
        val rows = items.filterNot { it is MessageListViewItem.Footer }
        runBlocking { submitMessages(rows, Dispatchers.Unconfined) }
        updateFooter((items.lastOrNull() as? MessageListViewItem.Footer)?.text)
    }

    fun createAdapter(
        fontSizes: FontSizes = createFontSizes(),
        previewLines: Int = 0,
        senderAboveSubject: Boolean = false,
        showContactPicture: Boolean = true,
        showingThreadedList: Boolean = true,
        showAccountIndicator: Boolean = false,
        dateTimeFormat: MessageListDateTimeFormat = DATE_TIME_FORMAT,
        formatDate: (Long) -> String = { "12:34" },
    ): MessageListAdapter {
        val appearance = MessageListPreferences(
            groupConversations = showingThreadedList, showMessageAvatar = showContactPicture,
            senderAboveSubject = senderAboveSubject, excerptLines = previewLines, dateTimeFormat = dateTimeFormat,
            showAccountIndicator = showAccountIndicator, typography = MessageListTypography(fontSizes),
        )

        @OptIn(ExperimentalTime::class)
        return MessageListAdapter(
            layoutInflater = LayoutInflater.from(context),
            listItemListener = listItemListener,
            appearance = { appearance },
            contactsPictureLoader = contactsPictureLoader,
            formatDate = formatDate,
        )
    }

    fun createMessageListItem(
        account: LegacyAccount = createLegacyAccount(),
        subject: String? = "irrelevant",
        threadCount: Int = 0,
        messageDate: Long = 0L,
        internalDate: Long = 0L,
        displayName: CharSequence = "irrelevant",
        displayAddress: Address? = Address.parse("irrelevant@domain.example").first(),
        previewText: String = "irrelevant",
        isMessageEncrypted: Boolean = false,
        isRead: Boolean = false,
        isStarred: Boolean = false,
        isAnswered: Boolean = false,
        isForwarded: Boolean = false,
        hasAttachments: Boolean = false,
        uniqueId: Long = 0L,
        folderId: Long = 0L,
        messageUid: String = "irrelevant",
        databaseId: Long = 0L,
        threadRoot: Long = 0L,
    ): MessageListItem {
        return MessageListItem(
            account,
            subject,
            threadCount,
            messageDate,
            internalDate,
            displayName,
            displayAddress,
            previewText,
            isMessageEncrypted,
            isRead,
            isStarred,
            isAnswered,
            isForwarded,
            hasAttachments,
            uniqueId,
            folderId,
            messageUid,
            databaseId,
            threadRoot,
            contactColor = -1,
        )
    }

    private fun createLegacyAccount(): LegacyAccount {
        return LegacyAccount(
            id = SOME_ACCOUNT_ID,
            name = "irrelevant",
            email = "irrelevant@example.com",
            profile = createProfile(),
            incomingServerSettings = createServerSettings(),
            outgoingServerSettings = createServerSettings(),
            identities = listOf(
                Identity(
                    description = null,
                    name = "irrelevant",
                    email = "irrelevant@example.com",
                ),
            ),
        )
    }

    private fun createProfile(): ProfileDto {
        return ProfileDto(
            id = SOME_ACCOUNT_ID,
            name = "irrelevant",
            color = 0xFF00FF,
            avatar = AvatarDto(
                accountId = SOME_ACCOUNT_ID,
                avatarType = AvatarTypeDto.MONOGRAM,
                avatarMonogram = "ab",
                avatarImageUri = null,
                avatarIconName = null,
            ),
        )
    }

    private fun createServerSettings(): ServerSettings {
        return ServerSettings(
            type = "imap",
            host = "irrelevant",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "irrelevant",
            password = "irrelevant",
            clientCertificateAlias = null,
        )
    }

    fun MessageListAdapter.createAndBindView(
        item: MessageListItem = createMessageListItem(),
        rowContext: Context = context,
    ): View {
        replaceRows(item)
        val holder = onCreateViewHolder(LinearLayout(rowContext), 0)
        onBindViewHolder(holder, 0)
        return holder.itemView
    }

    fun secondLine(senderOrSubject: String, preview: String) = "$senderOrSubject – $preview"

    val View.accountIndicatorView: View get() = findViewById(MessageListR.id.message_list_account_indicator)
    val View.starView: View get() = findViewById(MessageListR.id.message_list_star)
    val View.contactPictureContainerView: View get() = findViewById(MessageListR.id.message_list_avatar)
    val View.threadCountView: TextView get() = findViewById(MessageListR.id.message_list_thread_count)
    val View.firstLineView: TextView get() = findViewById(MessageListR.id.message_list_first_line)
    val View.secondLineView: TextView get() = findViewById(MessageListR.id.message_list_second_line)
    val View.attachmentCountView: View get() = findViewById(MessageListR.id.message_list_attachment)
    val View.dateView: TextView get() = findViewById(MessageListR.id.message_list_date)

    private fun Assert<View>.isVisible() = given { actual ->
        if (!actual.isVisible) {
            expected("View to be visible ($actual)")
        }
    }

    private fun Assert<View>.isGone() = given { actual ->
        if (!actual.isGone) {
            expected("View to be gone ($actual)")
        }
    }

    private fun Assert<View>.isSelected() = given { actual ->
        if (!actual.isSelected) {
            expected("View to be selected ($actual)")
        }
    }

    private fun Assert<View>.isNotSelected() = given { actual ->
        if (actual.isSelected) {
            expected("View to not be selected ($actual)")
        }
    }

    private fun Assert<CharSequence>.isMissingSubjectText() {
        isEqualTo(context.getString(R.string.general_no_subject))
    }

    private fun Assert<CharSequence>.firstAbsoluteSizeSpanValue() = transform { text ->
        val spans = (text as Spanned).getSpans(0, text.length, AbsoluteSizeSpan::class.java)
        spans.firstOrNull()?.size
    }

    private val TextView.textString: String
        get() = text.toString()

}
