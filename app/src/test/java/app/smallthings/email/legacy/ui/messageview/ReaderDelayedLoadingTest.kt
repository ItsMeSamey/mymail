package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import assertk.assertions.isEqualTo
import android.content.IntentSender
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.Menu
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewStub
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import androidx.core.graphics.ColorUtils
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.descendants
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import app.smallthings.email.legacy.ui.messagedetails.CryptoDetails
import app.smallthings.email.legacy.ui.messagedetails.MessageDetailEvent
import app.smallthings.email.legacy.ui.messagedetails.MessageDetailsAppearance
import app.smallthings.email.legacy.ui.messagedetails.MessageDetailsFragment
import app.smallthings.email.legacy.ui.messagedetails.MessageDetailsState
import app.smallthings.email.legacy.ui.messagedetails.MessageDetailsUi
import app.smallthings.email.legacy.ui.messagedetails.MessageDetailsViewModel
import app.smallthings.email.legacy.ui.messagedetails.Participant
import app.smallthings.email.legacy.view.MessageCryptoDisplayStatus
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.android.R as ThemeR
import app.smallthings.email.compat.core.android.common.contact.ContactPermissionResolver
import app.smallthings.email.compat.core.android.common.contact.ContactRepository
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.core.ui.nativeui.NativeXmlButton
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.core.ui.theme.api.ThemeProvider
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.ReaderTestApp
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.activity.MessageLoaderHelper
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory.PreparedReaderImagePolicy
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.message.html.DisplayHtml
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.messagelist.MessageListInfo
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import app.smallthings.email.legacy.view.NativeReaderAccountBadge
import app.smallthings.email.legacy.view.ReaderHeaderFooter
import app.smallthings.email.legacy.view.ReaderSenderHeading
import app.smallthings.email.legacy.view.MessageHeader
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.view.allowsPictures
import app.smallthings.email.legacy.view.submission
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.WebViewConfigProvider
import app.smallthings.email.legacy.view.NonLockingScrollView
import app.smallthings.email.legacy.view.ToolableViewAnimator
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.time.Duration
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import app.smallthings.email.legacy.contacts.ContactImageBitmapDecoderFactory
import app.smallthings.email.legacy.contacts.ContactLetterBitmapConfig
import app.smallthings.email.legacy.contacts.ContactLetterBitmapCreator
import app.smallthings.email.legacy.contacts.ContactLetterExtractor
import app.smallthings.email.legacy.contacts.ContactPhotoLoader
import app.smallthings.email.legacy.contacts.ContactPictureGlideModule
import app.smallthings.email.legacy.contacts.ContactPictureLoader
import app.smallthings.email.compat.legacy.mailstore.MessageDetailsAccessor
import app.smallthings.email.compat.legacy.message.extractors.PreviewResult
import app.smallthings.email.legacy.ui.messagelist.MessageListItemMapper
import app.smallthings.email.legacy.ui.NativeContactAvatarView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import android.graphics.drawable.Drawable
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import smallthingz.ui.animation.ColorTransition
import smallthingz.ui.animation.view.ViewColorTransition
import smallthingz.ui.components.NativeBackdropBinding
import smallthingz.ui.graphics.NoiseDrawable
import smallthingz.ui.graphics.NoiseTexture
import org.junit.Test
import org.junit.Assert.assertThrows
import org.openintents.openpgp.util.OpenPgpIntentStarter
import org.koin.core.context.loadKoinModules
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.argThat
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.spy
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.same
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers

@Config(
    application = ReaderTestApp::class,
    shadows = [ReaderDelayedLoadingTest.ManualBodyWorker::class],
    sdk = [35],
    qualifiers = "en-rUS-w320dp-h480dp-notnight-mdpi",
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class ReaderDelayedLoadingTest : LegacyUiRobolectricTest() {
    open class Host : FragmentActivity(),
        MessageViewFragment.MessageViewFragmentListener by mock<MessageViewFragment.MessageViewFragmentListener>(),
        MessageViewContainerFragment.MessageViewContainerListener {
        val selectedPages = mutableListOf<MessageReference>()
        override fun setActiveMessage(messageReference: MessageReference) {
            selectedPages += messageReference
        }

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(ThemeR.style.Theme2_Main_DayNight)
            super.onCreate(savedInstanceState)
        }
    }

    @Test
    fun splitPlaceholderRevokesHomeOwnerBeforeRemovalEvenWhenListHasFocus() = exercise(focusWindow = true) {
        val theme = app.smallthings.email.android.provider.TbThemeProvider()
        host.setTheme(theme.appThemeResourceId)
        host.window.decorView.context.setTheme(theme.appThemeResourceId)
        loadKoinModules(module {
            single<app.smallthings.email.legacy.controller.MessagingController> { mock() }
            single<app.smallthings.email.legacy.ui.base.AppLanguageManager> { mock() }
            single<ContactPictureLoader> { mock() }
            single<ThemeProvider> { theme }
        })
        val selected = indexedForecastRow()
        val mailbox = mock<app.smallthings.email.legacy.ui.messagelist.MessageListViewModel>()
        whenever(mailbox.getMessageListLiveData()).thenReturn(androidx.lifecycle.MutableLiveData(
            MessageListInfo(listOf(selected), false, false, false, false)))
        host.setContentView(R.layout.split_message_list)
        // FragmentContainerView accepts fragment-owned children only.
        val listPage = androidx.fragment.app.Fragment(android.R.layout.simple_list_item_1)
        val manager = host.supportFragmentManager
        manager.beginTransaction().replace(R.id.message_list_container, listPage).commitNow()
        val listRoot = listPage.requireView().apply { isFocusableInTouchMode = true }
        val pane = MessageViewContainerFragment.newInstance(reference, true)
        pane.setViewModel(mailbox)
        manager.beginTransaction().replace(R.id.message_view_container, pane).commitNow()
        pane.isActive = true
        advance(160)
        val page = checkNotNull(pane.readerForMcpFormat())
        val oldRoot = pane.requireView()
        // Use Home's real placeholder transactions with this mounted, resumed manager,
        // as in ReaderWarmupPaneTest. The launcher and account services are outside this fixture.
        val home = Robolectric.buildActivity(MessageHomeActivity::class.java).get()
        ReflectionHelpers.setField(home, "mFragments",
            ReflectionHelpers.getField<androidx.fragment.app.FragmentController>(host, "mFragments"))
        ReflectionHelpers.setField(home, "displayMode", MessageHomeActivity.DisplayMode.SPLIT_VIEW)
        ReflectionHelpers.setField(home, "messageViewContainerFragment", pane)
        ReflectionHelpers.setField(home, "messageViewPlaceHolder", PlaceholderFragment())
        ReflectionHelpers.setField(home, "messageListFragment", mock<app.smallthings.email.legacy.ui.messagelist.MessageListFragment>())
        assertTrue(listRoot.requestFocusFromTouch())
        assertSame(listRoot, host.window.decorView.findFocus())
        assertTrue(oldRoot.isAttachedToWindow && oldRoot.isShown)
        assertTrue(pane.ownsReaderAction(page))
        assertTrue(home.ownsReaderPane(pane))
        assertFalse(home.ownsReaderPane(MessageViewContainerFragment()))
        ReflectionHelpers.callInstanceMethod<Unit>(home, "showMessageViewPlaceHolder")
        assertTrue("Outgoing root is still attached before transaction execution", oldRoot.isAttachedToWindow)
        assertSame(pane, manager.findFragmentById(R.id.message_view_container))
        assertFalse(home.ownsReaderPane(pane))
        manager.executePendingTransactions()
        assertFalse(oldRoot.isAttachedToWindow)
        assertTrue(manager.findFragmentById(R.id.message_view_container) is PlaceholderFragment)
    }

    @Test
    fun readerGeometryTraceRecordsOnePairPerPhaseAndDiscardsAnUnselectedView() = exercise {
        val selection = Any()
        val phases = mutableListOf<String>()
        ReaderOpenQaTrace.observeForQa { owner, phase, _, _, _ ->
            if (owner !== selection) return@observeForQa
            phases += phase
        }
        try {
            fun trace(): ReaderOpenQaTrace.Trace {
                ReaderOpenQaTrace.setSelectionForQa(selection)
                return checkNotNull(ReaderOpenQaTrace.takeSelection())
            }

            fun measure(width: Int, height: Int) {
                top.forceLayout()
                top.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            }

            top.setCompactActions(true)
            var active = false
            top.traceFirstGeometry(trace(), isActive = { active }) { true }
            measure(318, 479)
            top.layout(0, 0, 318, 479)
            assertTrue(phases.isEmpty())
            active = true
            measure(319, 480)
            top.layout(0, 0, 319, 480)
            val first = phases.toList()
            assertEquals("selected-first-measure-start", first.first())
            assertEquals(listOf("selected-first-measure-complete", "selected-first-layout-start",
                "selected-first-layout-complete"), first.takeLast(3))
            assertEquals(listOf("reader-detached-remainder-probe-start", "reader-detached-remainder-probe-complete"),
                first.filter { it.startsWith("reader-detached-remainder-probe") })
            assertEquals(listOf("reader-parent-first-measure-start", "reader-parent-first-measure-complete"),
                first.filter { it.startsWith("reader-parent-first-measure") })
            assertEquals(2, first.count { "-action-strip-probe-" in it })
            measure(320, 481)
            top.layout(0, 0, 320, 481)
            assertEquals(first, phases)

            var selected = true
            top.traceFirstGeometry(trace(), isActive = { true }) { selected }
            measure(320, 482)
            val beforeDeactivation = phases.toList()
            selected = false
            top.layout(0, 0, 320, 482)
            selected = true
            measure(320, 483)
            top.layout(0, 0, 320, 483)
            assertEquals(beforeDeactivation, phases)

            top.traceFirstGeometry(trace(), isActive = { true }) { true }
            reader.pauseSelectedFrame()
            measure(320, 484)
            top.layout(0, 0, 320, 484)
            assertEquals(beforeDeactivation, phases)

            ReaderOpenQaTrace.observeForQa { _, _, _, _, _ -> throw IllegalStateException("observer failure") }
            top.traceFirstGeometry(trace(), isActive = { true }) { true }
            measure(320, 485)
            top.layout(0, 0, 320, 485)
            assertEquals(485, top.measuredHeight)
            assertEquals(485, top.height)
        } finally {
            top.clearFirstGeometryTrace()
            ReaderOpenQaTrace.observeForQa(null)
        }
    }

    @Test
    fun selectedReaderReturnsUnavailableCryptoPromptToLoader() = exercise {
        ReflectionHelpers.setField(reader, "isActive", true)
        val sender = mock<IntentSender>()
        val request = 17
        val masked = request or MessageViewFragment.REQUEST_MASK_LOADER_HELPER
        val failure = IntentSender.SendIntentException("Synthetic unavailable prompt")
        org.mockito.Mockito.mockStatic(OpenPgpIntentStarter::class.java).use { starter ->
            starter.`when`<Unit> { OpenPgpIntentStarter.startIntentSenderForResult(reader, sender, masked) }
                .thenThrow(failure)
            assertSame(failure, assertThrows(IntentSender.SendIntentException::class.java) {
                callbacks.startIntentSenderForMessageLoaderHelper(sender, request)
            })
            starter.verify { OpenPgpIntentStarter.startIntentSenderForResult(reader, sender, masked) }
        }
    }

    @Test
    fun inactiveReaderDefersCryptoPromptUntilSelected() = exercise {
        ReflectionHelpers.setField(reader, "isActive", false)
        val sender = mock<IntentSender>()
        val request = 17
        org.mockito.Mockito.mockStatic(OpenPgpIntentStarter::class.java).use { starter ->
            assertFalse(callbacks.startIntentSenderForMessageLoaderHelper(sender, request))
            starter.verifyNoInteractions()
            ReflectionHelpers.setField(reader, "isActive", true)
            assertTrue(callbacks.startIntentSenderForMessageLoaderHelper(sender, request))
            starter.verify {
                OpenPgpIntentStarter.startIntentSenderForResult(reader, sender, request or MessageViewFragment.REQUEST_MASK_LOADER_HELPER)
            }
        }
    }

    @Test
    fun heldSwipePreparesOnceWhenLatePageStartsOrGetsItsFirstLayout() = exercise {
        checkLateSwipe(layoutFirst = true)
        checkLateSwipe(layoutFirst = false)
    }

    @Test
    fun retiredLateSwipeDoesNotPrepareOnMount() = exercise {
        checkLateSwipe(layoutFirst = false, retire = true)
    }

    private fun Session.checkLateSwipe(layoutFirst: Boolean, retire: Boolean = false) {
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.registry.currentState = Lifecycle.State.CREATED
        val pool = mock<ReaderBodyPool> { on { hasReady }.thenReturn(true) }
        val context = object : android.content.ContextWrapper(host), ReaderBodyPool.Owner {
            override val readerBodyPool = pool
        }
        val mountedTop = top
        (mountedTop.parent as android.view.ViewGroup).removeView(mountedTop)
        val root = FrameLayout(context).apply { addView(mountedTop) }
        host.setContentView(root)
        val viewport = top.findViewById<View>(R.id.message_scrollview)
        val slot = top.findViewById<View>(R.id.reader_body_slot)
        fun traverse(width: Int) {
            val exact = View.MeasureSpec.EXACTLY
            // A reparented subtree can retain measure caches from its earlier identical bounds.
            top.forceLayout()
            viewport.forceLayout()
            (slot.parent as View).forceLayout()
            slot.forceLayout()
            root.forceLayout()
            root.measure(View.MeasureSpec.makeMeasureSpec(width, exact), View.MeasureSpec.makeMeasureSpec(480, exact))
            root.layout(0, 0, width, 480)
            root.viewTreeObserver.dispatchOnPreDraw()
            assertTrue("Owned viewport laidOut=${viewport.isLaidOut} height=${viewport.height}; " +
                "body laidOut=${slot.isLaidOut} top=${slot.top} height=${slot.height}; " +
                "page=${top.width}x${top.height} root=${root.width}x${root.height}",
                viewport.isLaidOut && slot.isLaidOut && viewport.height > slot.top)
        }
        val parent = mock<MessageViewContainerFragment> { on { isSwipeTarget(reference) }.thenReturn(true) }
        val page = spy(reader)
        doReturn(root).whenever(page).view
        doReturn(owner).whenever(page).viewLifecycleOwner
        doReturn(parent).whenever(page).parentFragment
        val row = mock<MessageListItem>()
        whenever(row.account).thenReturn(account)
        whenever(row.folderId).thenReturn(reference.folderId)
        whenever(row.databaseId).thenReturn(317L)
        whenever(row.messageReference).thenReturn(reference)
        whenever(row.uniqueId).thenReturn(17L)
        whenever(row.threadCount).thenReturn(1)
        whenever(row.subject).thenReturn("Late neighboring message")
        whenever(row.displayName).thenReturn("Local sender")
        whenever(row.previewText).thenReturn("Local pending excerpt")
        top.isSelectedReader = { false }
        // Bind the real pending header/excerpt before requesting work in the synthetic late lifecycle.
        // This test isolates the renderer-start hook and leaves the independent envelope worker inactive.
        page.refreshLoadingHeader(MessageListInfo(listOf(row), false, false, false, false))
        ReflectionHelpers.setField(page, "pendingRow", row)
        top.renderPlainFormat = false
        try {
            if (layoutFirst) traverse(320)
            assertFalse(page.prepareSwipeDocument())
            assertFalse(page.prepareSwipeDocument())
            verify(parent, never()).prioritizeSwipeRenderer(any())
            if (retire) page.retireSwipeDocument()
            owner.registry.currentState = Lifecycle.State.STARTED
            if (!layoutFirst) {
                verify(parent, never()).prioritizeSwipeRenderer(any())
                traverse(320)
            }
            traverse(321)
            val expectedReference = reference
            verify(parent, times(if (retire) 0 else 1)).prioritizeSwipeRenderer(
                argThat { this.reference == expectedReference && databaseId == 317L },
            )
            assertFalse(page.readerLoadStarted)
        } finally {
            page.retireSwipeDocument()
            owner.registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    @Test
    fun detailsWarningReturnsOnlyToTheSelectedAccountAfterNavigatingBackFromItsNeighbor() = exercise {
        val theme = app.smallthings.email.android.provider.TbThemeProvider()
        host.setTheme(theme.appThemeResourceId)
        host.window.decorView.context.setTheme(theme.appThemeResourceId)
        assertTrue(host.window.decorView.context.theme.resolveAttribute(R.attr.openpgp_grey, android.util.TypedValue(), true))
        val otherAccount = UiFakeLegacyAccount.create(id = AccountIdFactory.create(), name = "Other mailbox")
        val accounts = org.koin.core.context.GlobalContext.get().get<LegacyAccountManager>()
        whenever(accounts.findById(otherAccount.id)).thenReturn(otherAccount)
        whenever(accounts.tryGetLoadedAccount(otherAccount.id)).thenReturn(otherAccount)
        val firstRow = indexedForecastRow().copy(displayName = "First sender", fromAddress = Address("first@example.invalid", "First sender"))
        val otherRow = firstRow.copy(account = otherAccount, displayName = "Other sender", uniqueId = 43L,
            fromAddress = Address("other@example.invalid", "Other sender"))
        assertEquals(firstRow.messageUid, otherRow.messageUid)
        assertFalse(firstRow.messageReference == otherRow.messageReference)
        val list = androidx.lifecycle.MutableLiveData(MessageListInfo(listOf(firstRow, otherRow), false, false, false, false))
        val mailbox = mock<app.smallthings.email.legacy.ui.messagelist.MessageListViewModel>()
        whenever(mailbox.getMessageListLiveData()).thenReturn(list)

        val details = mock<MessageDetailsViewModel>()
        val effects = kotlinx.coroutines.flow.MutableSharedFlow<MessageDetailEvent>(extraBufferCapacity = 1)
        val state = MutableStateFlow<MessageDetailsState>(MessageDetailsState.Loading)
        whenever(details.uiEvents).thenReturn(effects)
        whenever(details.uiState).thenReturn(state)
        org.mockito.kotlin.doAnswer { call ->
            val item = listOf(firstRow, otherRow).single { it.messageReference == call.getArgument<MessageReference>(0) }
            val address = requireNotNull(item.fromAddress)
            state.value = MessageDetailsState.DataLoaded(MessageDetailsAppearance(false, true),
                MessageDetailsUi("Synthetic date", CryptoDetails(MessageCryptoDisplayStatus.UNENCRYPTED_SIGN_INSECURE, true),
                    listOf(Participant(item.displayName, address.address, null)), emptyList(), emptyList(), emptyList(),
                    emptyList(), emptyList(), null))
            Unit
        }.whenever(details).initialize(any())
        org.mockito.kotlin.doAnswer { assertTrue(effects.tryEmit(MessageDetailEvent.ShowCryptoWarning)) }.whenever(details).onCryptoStatusClicked()
        loadKoinModules(module {
            viewModel<MessageDetailsViewModel> { details }
            single<app.smallthings.email.legacy.controller.MessagingController> { mock() }
            single<ContactPictureLoader> { mock() }
            single<ThemeProvider> { theme }
        })

        val slot = FrameLayout(host).apply { id = View.generateViewId() }
        host.setContentView(slot)
        val parent = MessageViewContainerFragment.newInstance(reference, true)
        parent.setViewModel(mailbox)
        host.supportFragmentManager.beginTransaction().add(slot.id, parent).commitNow()
        parent.isActive = true
        fun traverse(view: View) {
            advance(64)
            view.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 800, 1000)
            advance(64)
        }
        traverse(slot)
        val fm = parent.childFragmentManager
        val first = fm.findFragmentByTag("f42") as MessageViewFragment
        assertTrue(parent.showNextMessage())
        traverse(slot)
        val other = fm.findFragmentByTag("f43") as MessageViewFragment
        assertEquals(otherRow.messageReference, parent.messageReference)
        assertTrue(parent.showPreviousMessage())
        traverse(slot)
        assertSame(first, fm.findFragmentByTag("f42"))
        assertSame(other, fm.findFragmentByTag("f43"))
        assertEquals(reference, parent.messageReference)
        assertTrue(first.isResumed)
        assertFalse(other.isResumed)
        val currentCrypto = mock<MessageCryptoPresenter>()
        val neighborCrypto = mock<MessageCryptoPresenter>()
        ReflectionHelpers.setField(first, "messageCryptoPresenter", currentCrypto)
        ReflectionHelpers.setField(other, "messageCryptoPresenter", neighborCrypto)
        whenever(localMessage.makeMessageReference()).thenReturn(reference)
        whenever(localMessage.databaseId).thenReturn(firstRow.databaseId)
        whenever(localMessage.from).thenReturn(arrayOf(requireNotNull(firstRow.fromAddress)))
        for (kind in listOf(Message.RecipientType.TO, Message.RecipientType.CC, Message.RecipientType.BCC)) {
            whenever(localMessage.getRecipients(kind)).thenReturn(emptyArray())
        }
        whenever(localMessage.replyTo).thenReturn(emptyArray())
        whenever(localMessage.getHeader(any())).thenReturn(emptyArray())
        whenever(localMessage.sentDate).thenReturn(Date(1_700_000_000_000L))
        val callbacks = ReflectionHelpers.getField<MessageLoaderHelper.MessageLoaderCallbacks>(first, "messageLoaderCallbacks")
        callbacks.onMessageDataLoadFinished(localMessage)
        val header = first.requireView().findViewById<View>(R.id.participants_container)
        assertTrue(header.isShown && header.isEnabled && header.performClick())
        fm.executePendingTransactions()
        val sheet = fm.findFragmentByTag("message_details") as MessageDetailsFragment
        verify(details).initialize(reference)
        val sheetView = sheet.requireDialog().window!!.decorView
        traverse(sheetView)
        val labels = (sheetView as ViewGroup).descendants.filterIsInstance<TextView>().map { it.text.toString() }.toList()
        assertTrue("Selected sender missing from Details: $labels", labels.any { it.contains("First sender") })
        assertFalse(labels.any { it.contains("Other sender") })
        val title = sheetView.findViewById<TextView>(R.id.crypto_status_title)
        val rows = sheetView.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.message_details_list)
        val action = requireNotNull(rows.findContainingItemView(title))
        assertTrue(action.isShown && action.performClick())
        advance(64)
        verify(details).onCryptoStatusClicked()
        verify(neighborCrypto, never()).onClickShowCryptoWarningDetails()
        verify(currentCrypto).onClickShowCryptoWarningDetails()
    }

    @Test
    fun restoredDetailsDropsAnUnownedLegacyActionAndDeliversTheMatchingScopedResultOnce() = exercise {
        val theme = app.smallthings.email.android.provider.TbThemeProvider()
        loadKoinModules(module { single<ThemeProvider> { theme } })
        val fm = host.supportFragmentManager
        val otherReference = reference.copy(accountId = AccountIdFactory.create())
        val other = MessageViewFragment.newInstance(otherReference, false)
        fm.beginTransaction().add(other, "different-account").setMaxLifecycle(other, Lifecycle.State.CREATED).commitNow()
        reader.setMenuVisibility(false)
        other.setMenuVisibility(true)
        // Neither page is STARTED. The pre-upgrade action has no way to say which account opened it.
        fun action(value: String) = Bundle().apply { putString(MessageDetailsFragment.RESULT_ACTION, value) }
        fm.setFragmentResult(MessageDetailsFragment.LEGACY_RESULT_KEY, action(MessageDetailsFragment.ACTION_SEARCH_KEYS))
        fm.setFragmentResult(MessageDetailsFragment.resultKey(otherReference), action(MessageDetailsFragment.ACTION_SHOW_WARNING))
        val saved = Bundle()
        ReflectionHelpers.setField(reader, "mView", null)
        activityController.pause().saveInstanceState(saved).stop()

        Robolectric.buildActivity(Host::class.java).create(saved).use { recreated ->
            val restored = recreated.get().supportFragmentManager
            val originalPage = restored.findFragmentByTag("reader") as MessageViewFragment
            val selectedPage = restored.findFragmentByTag("different-account") as MessageViewFragment
            assertEquals(reference, originalPage.messageReference)
            assertEquals(otherReference, selectedPage.messageReference)
            val originalCrypto = mock<MessageCryptoPresenter>()
            val selectedCrypto = mock<MessageCryptoPresenter>()
            ReflectionHelpers.setField(originalPage, "messageCryptoPresenter", originalCrypto)
            ReflectionHelpers.setField(selectedPage, "messageCryptoPresenter", selectedCrypto)
            recreated.start().resume().visible()
            restored.beginTransaction().setMaxLifecycle(originalPage, Lifecycle.State.STARTED)
                .setMaxLifecycle(selectedPage, Lifecycle.State.STARTED).commitNow()
            advance(32)
            verify(originalCrypto, never()).onClickSearchKey()
            verify(selectedCrypto, never()).onClickSearchKey()
            verify(originalCrypto, never()).onClickShowCryptoWarningDetails()
            verify(selectedCrypto).onClickShowCryptoWarningDetails()
            recreated.pause().stop().restart().start().resume()
            advance(32)
            verify(selectedCrypto).onClickShowCryptoWarningDetails()
            verify(selectedCrypto, never()).onClickSearchKey()
        }
    }

    private enum class EagerRoute { RETAINED_PAGE, BACKGROUND, UNCLAIMED }

    @Test @Config(sdk = [28, 35])
    fun returningToARetainedPageKeepsItsClaimedBlockedRead() = exercise(withRetainedPages = true) {
        exerciseEagerRead(EagerRoute.RETAINED_PAGE)
    }

    @Test @Config(sdk = [28, 35])
    fun backgroundingThePagerKeepsItsClaimedBlockedRead() = exercise(withRetainedPages = true) {
        exerciseEagerRead(EagerRoute.BACKGROUND)
    }

    @Test @Config(sdk = [28, 35])
    fun navigatingBeforeClaimCancelsEagerWorkAndReturningReadsFreshStorage() = exercise(withRetainedPages = true) {
        exerciseEagerRead(EagerRoute.UNCLAIMED)
    }

    private fun Session.exerciseEagerRead(route: EagerRoute) {
        val parent = reader.parentFragment as MessageViewContainerFragment
        assertTrue(parent.isResumed)
        assertTrue(ReflectionHelpers.getField<Boolean>(parent, "viewStateRestored"))
        val neighbor = MessageReference(reference.accountId, reference.folderId, "neighbor")
        val adapter = ReflectionHelpers.getField<Any>(parent, "mountedAdapter")
        ReflectionHelpers.getField<MessageReaderPager?>(parent, "pager")?.close()
        ReflectionHelpers.setField(parent, "pager", null)
        ReflectionHelpers.setField(adapter, "mailbox", MessageReaderMailbox.EMPTY)
        parent.isActive = true
        ReflectionHelpers.setField(adapter, "mailbox", MessageReaderMailbox(listOf(
            MessageReaderPage(reference, 71001), MessageReaderPage(neighbor, 71002),
        )))
        ReflectionHelpers.setField(parent, "activeMessageReference", null)
        val viewPager = mock<androidx.viewpager2.widget.ViewPager2>()
        val originalPager = ReflectionHelpers.getField<androidx.viewpager2.widget.ViewPager2>(parent, "mountedPagerView")
        ReflectionHelpers.setField(parent, "mountedPagerView", viewPager)
        val pageChanges = ReflectionHelpers.getField<androidx.viewpager2.widget.ViewPager2.OnPageChangeCallback>(parent, "pageChangeCallback")
        whenever(viewPager.scrollState).thenReturn(androidx.viewpager2.widget.ViewPager2.SCROLL_STATE_IDLE)
        fun select(index: Int) {
            whenever(viewPager.currentItem).thenReturn(index)
            pageChanges.onPageSelected(index)
        }

        val db = mock<app.smallthings.email.legacy.controller.MessagingController>()
        loadKoinModules(module { single<app.smallthings.email.legacy.controller.MessagingController> { db } })
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val firstExited = CountDownLatch(1)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val firstReadOwned = java.util.concurrent.atomic.AtomicReference<Boolean>()
        whenever(localMessage.isSet(Flag.X_DOWNLOADED_FULL)).thenReturn(true)
        whenever(db.loadSelectedReaderMessage(eq(account.id), eq(reference.folderId), eq(reference.uid), any())).thenAnswer {
            val current = it.getArgument<() -> Boolean>(3)
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                try {
                    check(release.await(5, TimeUnit.SECONDS))
                    firstReadOwned.set(current())
                    if (!firstReadOwned.get()) throw java.util.concurrent.CancellationException()
                } finally {
                    firstExited.countDown()
                }
            }
            localMessage
        }
        val managers = mock<androidx.loader.app.LoaderManager>()
        lateinit var receiver: androidx.loader.app.LoaderManager.LoaderCallbacks<LocalMessage?>
        lateinit var resident: app.smallthings.email.legacy.ui.message.LocalMessageLoader
        org.mockito.kotlin.doAnswer { call ->
            val id = call.getArgument<Int>(0)
            if (id == 1) {
                receiver = call.getArgument(2)
                resident = receiver.onCreateLoader(id, null) as app.smallthings.email.legacy.ui.message.LocalMessageLoader
                resident.apply { registerListener(id) { _, _ -> } }
            } else {
                androidx.loader.content.Loader<Any>(host).apply { registerListener(id) { _, _ -> } }
            }
        }.whenever(managers).restartLoader<Any>(any(), isNull<Bundle>(), any())
        val owned = MessageLoaderHelper(host, managers, host.supportFragmentManager, callbacks, mock(),
            org.koin.core.context.GlobalContext.get().get<LegacyAccountManager>())
        val originalHelper = ReflectionHelpers.getField<MessageLoaderHelper>(reader, "messageLoaderHelper")
        ReflectionHelpers.setField(reader, "messageLoaderHelper", owned)
        host.selectedPages.clear()
        top.isSelectedReader = { parent.isActive && parent.messageReference == reference }
        try {
            parent.startSelectedMessageLoad(reference)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            if (route != EagerRoute.UNCLAIMED) {
                select(0)
                assertTrue(reader.readerLoadStarted)
                assertNull(parent.takeInitialRead(reference))
            }
            if (route == EagerRoute.BACKGROUND) {
                activityController.pause().stop()
                activityController.restart().start().resume()
            } else {
                select(1)
                assertSame(reader, parent.childFragmentManager.findFragmentByTag("f71001"))
                assertEquals(neighbor, parent.messageReference)
                assertNull(parent.takeInitialRead(reference))
                select(0)
            }
            assertSame(reader, parent.childFragmentManager.findFragmentByTag("f71001"))
            assertEquals(reference, parent.messageReference)
            assertEquals(when (route) {
                EagerRoute.RETAINED_PAGE -> listOf(reference, neighbor, reference)
                EagerRoute.BACKGROUND -> listOf(reference)
                EagerRoute.UNCLAIMED -> listOf(neighbor, reference)
            }, host.selectedPages)
            release.countDown()
            assertTrue(firstExited.await(5, TimeUnit.SECONDS))
            assertEquals(route != EagerRoute.UNCLAIMED, firstReadOwned.get())
            val delivered = resident.loadInBackground()
            receiver.onLoadFinished(resident, delivered)
            assertSame("The retained native reader receives an authoritative local message", localMessage, delivered)
            assertSame(localMessage, ReflectionHelpers.getField<LocalMessage>(reader, "message"))
            assertFalse(ReflectionHelpers.getField<Boolean>(reader, "attachmentMetadataLoadFailed"))
            assertNull(top.findViewById<View>(R.id.reader_load_failure_retry))
            assertEquals(if (route == EagerRoute.UNCLAIMED) 2 else 1, calls.get())
        } finally {
            release.countDown()
            ReflectionHelpers.setField(parent, "mountedPagerView", originalPager)
            owned.onDestroy()
            ReflectionHelpers.setField(reader, "messageLoaderHelper", originalHelper)
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun directedLocalBodyCanUseTheSecondLeaseAfterIdleSpareWasMissed() = exercise {
        checkHeldRow(HeldRowCase.DIRECTED_MISSING_SPARE)
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun cancelDuringDirectedReadDoesNotConstructASecondRenderer() = exercise {
        checkHeldRow(HeldRowCase.DIRECTED_CANCEL)
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun remoteImagesDoNotConstructADirectedSpare() = exercise {
        checkHeldRow(HeldRowCase.DIRECTED_PICTURES)
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun memoryTrimDuringDirectedReadLeavesTheSpareEmpty() = exercise {
        checkHeldRow(HeldRowCase.DIRECTED_TRIM)
    }

    private enum class HeldRowCase {
        DIRECTED_MISSING_SPARE, DIRECTED_CANCEL, DIRECTED_PICTURES, DIRECTED_TRIM,
        CLAIM_POLICY_BEFORE_ENVELOPE, CLAIM_POLICY_AFTER_ENVELOPE,
        READING, DISPLAYED, REPEATED, CANCEL, REPLACED, OLD_GENERATION, ENCRYPTED, STALE_POLICY, LATE_CANCEL,
        DIRECT_BIND, RAW_FRAGMENT, NEW_GESTURE, IDLE_READ, IDLE_CANCEL, IDLE_CLAIM, IDLE_DIRECT, IDLE_RESIZE, LAYOUT_OFFER, LAST_OFFER, INTERIOR_PREVIOUS, INTERIOR_NEXT, LAYOUT_REFRESH, RESET_GENERATION, RESET_DOWN, LAYOUT_INPUT, FENCE_RESIZE, FOOTER_HEIGHT, FOOTER_FENCE, HELD_HEIGHT, HELD_FENCE, HELD_REVERT_AFTER_REVEAL,
        HELD_RESTORE_SPACE, HELD_RETARGET_WITHOUT_SPACE, HELD_SELECT_WITHOUT_SPACE, HELD_INVALIDATE_WITHOUT_SPACE,
        HELD_RESTORE_VISIBILITY, HELD_RETARGET_WHILE_HIDDEN, HELD_INVALIDATE_WHILE_HIDDEN,
        SELECTED_HEADER_REPLACED_PART, SELECTED_HEADER_REPLACED_ROW, SELECTED_HEADER_REVISED_BODY, SELECTED_HEADER_UNPROVEN_BODY,
    }

    @Test
    fun heldRowReplacementReissuesTheCanceledBoundedRead() = exercise { checkHeldRow(HeldRowCase.READING) }

    @Test
    fun heldRowReplacementRetriesOnceOnlyAfterItsRendererScrubs() = exercise { checkHeldRow(HeldRowCase.DISPLAYED) }

    @Test
    fun secondRowReplacementDuringScrubRetriesOnlyTheLatestRow() = exercise { checkHeldRow(HeldRowCase.REPEATED) }

    @Test
    fun canceledHeldRowCannotRestartFromItsNeutralCommit() = exercise { checkHeldRow(HeldRowCase.CANCEL) }

    @Test
    fun differentDatabaseRowCannotInheritTheHeldSource() = exercise { checkHeldRow(HeldRowCase.REPLACED) }

    @Test
    fun changedGenerationCannotInheritTheHeldSource() = exercise { checkHeldRow(HeldRowCase.OLD_GENERATION) }

    @Test
    fun newlyEncryptedRowCannotInheritTheHeldSource() = exercise { checkHeldRow(HeldRowCase.ENCRYPTED) }

    @Test
    fun heldRowChecksTheReplacementReadPolicyBeforeCheckout() = exercise { checkHeldRow(HeldRowCase.STALE_POLICY) }

    @Test
    fun cancelDuringTheReplacementReadDiscardsTheResult() = exercise { checkHeldRow(HeldRowCase.LATE_CANCEL) }

    @Test
    fun newGestureOverOutstandingNeutralResetRetriesPublicPreparation() = exercise {
        checkHeldRow(HeldRowCase.NEW_GESTURE)
    }

    @Test
    fun heldReaderFixtureCanBindDirectly() = exercise { checkHeldRow(HeldRowCase.DIRECT_BIND) }

    @Test
    fun heldReaderRendersAnHtmlFragmentWithoutDocumentWrappers() = exercise {
        checkHeldRow(HeldRowCase.RAW_FRAGMENT)
    }

    @Test
    @Config(sdk = [28, 35])
    fun untouchedAdjacentPreviewReadsAtIdleAndKeepsTheExcerptUntilGesture() = exercise {
        checkHeldRow(HeldRowCase.IDLE_READ)
    }

    @Test
    fun inputDuringIdlePreviewReadCannotTakeTheSpare() = exercise {
        checkHeldRow(HeldRowCase.IDLE_CANCEL)
    }

    @Test
    fun submittedIdlePreviewCanTransferOnDirectionBeforeItsFirstFence() = exercise { checkHeldRow(HeldRowCase.IDLE_CLAIM) }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi")
    fun claimedIdleBodyRetainsImagePolicyUntilTheNeighborEnvelopeArrives() =
        exercise { checkHeldRow(HeldRowCase.CLAIM_POLICY_BEFORE_ENVELOPE) }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi")
    fun claimedIdleBodyPublishesImagePolicyToTheAlreadyMountedNeighborEnvelope() =
        exercise { checkHeldRow(HeldRowCase.CLAIM_POLICY_AFTER_ENVELOPE) }

    @Test
    fun submittedIdlePreviewCanTransferToDirectSelectionWithoutGestureOwnership() = exercise { checkHeldRow(HeldRowCase.IDLE_DIRECT) }

    @Test
    fun optionalSelectedRendererAdoptionReturnsWhileAccountLockIsHeld() = exercise {
        checkHeldRow(HeldRowCase.IDLE_DIRECT, checkAdoptionContention = true)
    }

    @Test
    fun changedHeldViewportRebindsSubmittedForecastOnSameRenderer() = exercise { checkHeldRow(HeldRowCase.IDLE_RESIZE) }

    @Test
    fun firstPresentedPageMountsLocalNeighborAfterLayoutAndFreshIdles() = exercise { checkHeldRow(HeldRowCase.LAYOUT_OFFER) }

    @Test
    fun lastPresentedPagePreparesItsOnlyPriorNeighborOnTheExistingSpare() = exercise { checkHeldRow(HeldRowCase.LAST_OFFER) }

    @Test
    fun interiorReaderPreparesOnlyThePriorCompleteLocalNeighbor() = exercise { checkHeldRow(HeldRowCase.INTERIOR_PREVIOUS) }

    @Test
    fun interiorReaderPreparesOnlyTheFollowingCompleteLocalNeighbor() = exercise { checkHeldRow(HeldRowCase.INTERIOR_NEXT) }

    @Test
    fun retainedUnreadSelectionRereadsNeighborAfterItsNeutralReset() = exercise { checkHeldRow(HeldRowCase.LAYOUT_REFRESH) }

    @Test
    fun newerGenerationWhileNeutralResetIsPendingDoesNotRestartForecast() = exercise { checkHeldRow(HeldRowCase.RESET_GENERATION) }

    @Test
    fun touchDownWhileNeutralResetIsPendingReleasesTheCallbackForTheGesture() = exercise { checkHeldRow(HeldRowCase.RESET_DOWN) }

    @Test
    fun inputBeforeNeighborLayoutCancelsFirstPageOffer() = exercise { checkHeldRow(HeldRowCase.LAYOUT_INPUT) }

    // These ownership tests deliver the worker's completion explicitly, including stale results.
    @org.robolectric.annotation.Implements(org.smallthingz.blitz.MessageBodyView::class, isInAndroidSdk = false)
    open class ManualBodyWorker : org.robolectric.shadows.ShadowViewGroup() {
        @org.robolectric.annotation.Implementation(methodName = "render")
        protected fun waitForTestCompletion() = Unit
    }

    @org.robolectric.annotation.Implements(NativeMessageBodyView::class, isInAndroidSdk = false)
    class DelayedViewportFence : ManualBodyWorker() {
        val callbacks = ArrayDeque<() -> Unit>()

        @org.robolectric.annotation.Implementation
        protected fun afterPreviewLayout(action: () -> Unit) {
            callbacks.addLast(action)
        }
    }

    @Test
    @org.robolectric.annotation.Config(shadows = [DelayedViewportFence::class])
    fun completedResizeBetweenRequestedFenceAndCallbackKeepsStalePixelsHidden() = exercise {
        checkHeldRow(HeldRowCase.FENCE_RESIZE)
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi")
    fun predictedDocumentHeightEndsAtMountedCompactFooter() = exercise {
        checkHeldRow(HeldRowCase.FOOTER_HEIGHT)
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun mountedFooterResizeInvalidatesPendingPromotionFenceAtConstantPageHeight() = exercise {
        checkHeldRow(HeldRowCase.FOOTER_FENCE)
    }

    @Test
    @Config(sdk = [28, 35], qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun unpredictedSwipeMeasuresCurrentFooterViewportAfterMimeRead() = exercise {
        checkHeldRow(HeldRowCase.HELD_HEIGHT)
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun unpredictedSwipeRejectsFooterResizeAtVisualFenceAndReusesTheLease() = exercise {
        checkHeldRow(HeldRowCase.HELD_FENCE)
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun directHeldRevealRecoversIfFooterReturnsToOriginalHeightBeforePreDraw() = exercise {
        checkHeldRow(HeldRowCase.HELD_REVERT_AFTER_REVEAL)
    }

    @Test
    @Config(sdk = [28, 35], qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun heldBodyWaitsForAUsableViewportAfterTheTraversalBudget() = exercise {
        checkHeldRow(HeldRowCase.HELD_RESTORE_SPACE)
    }

    @Test
    @Config(sdk = [28, 35], qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun retargetingWhileTheHeldViewportHasNoSpaceRetiresTheWait() = exercise {
        checkHeldRow(HeldRowCase.HELD_RETARGET_WITHOUT_SPACE)
    }

    @Test
    @Config(sdk = [28, 35], qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun selectingWhileTheHeldViewportHasNoSpaceRetiresOnlyItsWait() = exercise {
        checkHeldRow(HeldRowCase.HELD_SELECT_WITHOUT_SPACE)
    }

    @Test
    @Config(sdk = [28, 35], qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun invalidatedHeldDocumentDoesNotScheduleAFrameWhenBodySpaceReturns() = exercise {
        checkHeldRow(HeldRowCase.HELD_INVALIDATE_WITHOUT_SPACE)
    }

    @Test
    @Config(sdk = [28, 35], qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun selectedHeaderRetiresChangedInlineRevisionWithIdenticalRowAndPart() = exercise {
        checkHeldRow(HeldRowCase.SELECTED_HEADER_REVISED_BODY)
    }

    @Test
    @Config(sdk = [28, 35], qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun unstampedSelectedHeaderCannotKeepTheVisibleHeldBody() = exercise {
        checkHeldRow(HeldRowCase.SELECTED_HEADER_UNPROVEN_BODY)
    }

    @Test
    @Config(sdk = [28, 35], qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun selectedHeaderRetiresTheVisibleHeldBodyWhenItsPartChanges() = exercise {
        checkHeldRow(HeldRowCase.SELECTED_HEADER_REPLACED_PART)
    }

    @Test
    @Config(sdk = [28, 35], qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun selectedHeaderRetiresTheVisibleHeldBodyWhenItsDatabaseRowChanges() = exercise {
        checkHeldRow(HeldRowCase.SELECTED_HEADER_REPLACED_ROW)
    }

    @Test
    @Config(sdk = [28, 35], qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun heldBodyRequestsAFreshFenceWhenItsAncestorIsShownAtTheSameBounds() = exercise {
        checkHeldRow(HeldRowCase.HELD_RESTORE_VISIBILITY)
    }

    @Test
    @Config(sdk = [28, 35], qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun retargetingWhileTheHeldAncestorIsHiddenDisarmsItsNaturalDraw() = exercise {
        checkHeldRow(HeldRowCase.HELD_RETARGET_WHILE_HIDDEN)
    }

    @Test
    @Config(sdk = [28, 35], qualifiers = "en-rUS-w320dp-h1600dp-notnight-mdpi", shadows = [DelayedViewportFence::class])
    fun invalidatingTheHiddenHeldDocumentDisarmsItsNextNaturalDraw() = exercise {
        checkHeldRow(HeldRowCase.HELD_INVALIDATE_WHILE_HIDDEN)
    }

    @Test
    fun retiredHeldTraversalInDispatchSnapshotCannotRemoveItsSuccessor() = exercise {
        val viewport = top.findViewById<View>(R.id.message_scrollview)
        val slot = top.findViewById<FrameLayout>(R.id.reader_body_slot)
        fun layoutPage() {
            val exact = View.MeasureSpec.EXACTLY
            top.measure(View.MeasureSpec.makeMeasureSpec(320, exact), View.MeasureSpec.makeMeasureSpec(1000, exact))
            top.layout(0, 0, 320, 1000)
        }
        layoutPage()
        val bounds = android.graphics.Rect(slot.left, slot.top, slot.right, viewport.height)
        assertTrue(slot.isShown && bounds.width() > 0 && bounds.height() > 0)
        val first = mock<SwipeDocumentPresentation>()
        val second = mock<SwipeDocumentPresentation>()
        val eligible: () -> Boolean = { true }
        val recover = MessageViewFragment::class.java.declaredMethods.single { it.name == "recoverHeldViewport" }
        recover.isAccessible = true
        fun register(body: SwipeDocumentPresentation) {
            ReflectionHelpers.setField(reader, "passiveBody", body)
            recover.invoke(reader, body, top, slot, viewport, "<p>local</p>", bounds, false, eligible, eligible)
        }
        val observer = slot.viewTreeObserver
        val handoff = object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                observer.removeOnPreDrawListener(this)
                reader.retireSwipeDocument()
                register(second)
                return true
            }
        }
        try {
            observer.addOnPreDrawListener(handoff)
            register(first)
            observer.dispatchOnPreDraw()
            verify(first).release()
            verify(first, never()).revealAfterFreshFence(any(), any())
            verify(second, never()).revealAfterFreshFence(any(), any())
            layoutPage()
            observer.dispatchOnPreDraw()
            verify(second).revealAfterFreshFence(any(), any())
        } finally {
            observer.removeOnPreDrawListener(handoff)
            reader.retireSwipeDocument()
        }
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "en-rUS-w320dp-h960dp-notnight-mdpi")
    fun temporarilyDetachedHeldPageRearmsOnlyTheCurrentTraversalOnReattach() = exercise {
        val content = top.parent as android.view.ViewGroup
        val params = top.layoutParams
        val slot = top.findViewById<FrameLayout>(R.id.reader_body_slot)
        val viewport = top.findViewById<View>(R.id.message_scrollview)
        fun layoutPage() {
            val exact = View.MeasureSpec.EXACTLY
            assertEquals(320, content.width)
            assertEquals(960, content.height)
            // Reattach clears descendant layout state; equal parent bounds can reuse cached measures.
            for (v in listOf(content, top, viewport, slot.parent as View, slot)) v.forceLayout()
            content.measure(View.MeasureSpec.makeMeasureSpec(content.width, exact),
                View.MeasureSpec.makeMeasureSpec(content.height, exact))
            content.layout(content.left, content.top, content.right, content.bottom)
            assertTrue("Page ${top.width}x${top.height} shown=${top.isShown} requested=${top.isLayoutRequested}",
                top.isShown && top.isLaidOut && !top.isLayoutRequested)
            assertTrue("Viewport ${viewport.width}x${viewport.height} laidOut=${viewport.isLaidOut} " +
                "requested=${viewport.isLayoutRequested} scrollY=${viewport.scrollY}",
                viewport.isLaidOut && !viewport.isLayoutRequested && viewport.scrollY == 0)
            assertTrue("Slot ${slot.width}x${slot.height} laidOut=${slot.isLaidOut} requested=${slot.isLayoutRequested}",
                slot.isShown && slot.isLaidOut && !slot.isLayoutRequested && slot.width > 0 && viewport.height > slot.top)
        }
        fun bounds() = android.graphics.Rect(slot.left, slot.top, slot.right, viewport.height)
        fun pending(): Any? = ReflectionHelpers.getField(reader, "heldViewportTraversal")
        fun frame(work: Any): Any? = ReflectionHelpers.getField(work, "frame")
        layoutPage()
        val recover = MessageViewFragment::class.java.declaredMethods.single { it.name == "recoverHeldViewport" }
        recover.isAccessible = true
        val eligible: () -> Boolean = { true }
        fun register(body: SwipeDocumentPresentation): Any {
            ReflectionHelpers.setField(reader, "passiveBody", body)
            recover.invoke(reader, body, top, slot, viewport, "<p>local</p>", bounds(), false, eligible, eligible)
            return checkNotNull(pending()).also { assertNotNull(frame(it)) }
        }
        val retired = mock<SwipeDocumentPresentation>()
        val current = mock<SwipeDocumentPresentation>()
        try {
            val old = register(retired)
            content.removeView(top)
            assertFalse(slot.isAttachedToWindow)
            assertNull(frame(old))
            reader.retireSwipeDocument()
            assertNull(pending())
            content.addView(top, params)
            layoutPage()
            slot.viewTreeObserver.dispatchOnPreDraw()
            verify(retired, never()).revealAfterFreshFence(any(), any())

            val expectedBounds = bounds()
            val work = register(current)
            val originalFrame = checkNotNull(frame(work))
            content.removeView(top)
            assertFalse(slot.isAttachedToWindow)
            assertSame(work, pending())
            assertNull(frame(work))
            content.addView(top, params)
            assertTrue(slot.isAttachedToWindow)
            assertSame(work, pending())
            assertNotSame(originalFrame, checkNotNull(frame(work)))
            layoutPage()
            assertEquals(expectedBounds, bounds())
            slot.viewTreeObserver.dispatchOnPreDraw()
            assertNull("Eligible current traversal must have been consumed", pending())
            slot.viewTreeObserver.dispatchOnPreDraw()
            verify(current, times(1)).revealAfterFreshFence(any(), any())
        } finally {
            if (top.parent == null) content.addView(top, params)
            reader.retireSwipeDocument()
        }
    }

    private fun Session.checkHeldRow(mode: HeldRowCase, checkAdoptionContention: Boolean = false) {
        // Robolectric has no AndroidX provider for the optional darkening API. Keep the real renderer,
        // source read, navigation and image policy; physical QA owns provider darkening qualification.
        org.mockito.Mockito.mockStatic(androidx.webkit.WebViewFeature::class.java).use {
            checkHeldRowWithHostProvider(mode, checkAdoptionContention)
        }
    }

    private fun Session.assertOptionalAdoptionDeclinesLockedOrReplacedAccount(
        accounts: LegacyAccountManager,
        adopt: () -> NativeMessageBodyView?,
    ) {
        val lock = java.util.concurrent.locks.ReentrantLock()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val leaving = CountDownLatch(1)
        val writer = Thread {
            lock.lock()
            try {
                entered.countDown()
                // Watchdog releases a blocking baseline so it can reach the ownership assertion.
                release.await(5, TimeUnit.SECONDS)
            } finally {
                leaving.countDown()
                lock.unlock()
            }
        }
        whenever(accounts.findById(account.id)).thenAnswer {
            lock.lock()
            try { account } finally { lock.unlock() }
        }
        whenever(accounts.tryGetLoadedAccount(account.id)).thenAnswer {
            if (!lock.tryLock()) null else try { account } finally { lock.unlock() }
        }
        writer.start()
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val busy = adopt()
            assertEquals("Optional renderer adoption did not return while the account lock was held", 1L, leaving.count)
            assertNull(busy)
        } finally {
            release.countDown()
            writer.join(5_000)
        }
        assertFalse(writer.isAlive)

        val replacement = account.copy()
        assertEquals(account, replacement)
        assertNotSame(account, replacement)
        whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(replacement)
        assertNull("An equal account object from another publication cannot claim the staged lease", adopt())
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w411dp-h891dp-notnight-420dpi", instrumentedPackages = ["org.smallthingz.blitz"],
        shadows = [org.smallthingz.blitz.PressedMessageLayout::class, org.smallthingz.blitz.PressedMessageLayout.OrdinaryWorker::class])
    fun releasedHiddenListLeaseRendersActualLocalNoticeAndReturnsToOrigin() = exerciseSoftwareReaderWindow {
        checkUnusedInboxStage(false)
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w411dp-h891dp-notnight-420dpi", instrumentedPackages = ["org.smallthingz.blitz"],
        shadows = [org.smallthingz.blitz.PressedMessageLayout::class, org.smallthingz.blitz.PressedMessageLayout.OrdinaryWorker::class])
    fun changedIndexedRowCannotRetireAListStageThroughAnotherSource() = exerciseSoftwareReaderWindow {
        checkUnusedInboxStage(true)
    }

    class PressedMessageHost : Host(), ReaderBodyPool.Owner {
        override val readerBodyPool by lazy { ReaderBodyPool(this) }
    }

    private fun exerciseSoftwareReaderWindow(block: Session.() -> Unit) {
        val application = org.robolectric.RuntimeEnvironment.getApplication()
        val pm = shadowOf(application.packageManager)
        val component = android.content.ComponentName(application, PressedMessageHost::class.java)
        val registered = android.content.pm.ActivityInfo(pm.addActivityIfNotPresent(component))
        val software = android.content.pm.ActivityInfo(registered).apply {
            flags = flags and android.content.pm.ActivityInfo.FLAG_HARDWARE_ACCELERATED.inv()
        }
        // Activity.attach reads this test component's manifest flags before creating its window.
        pm.addOrUpdateActivity(software)
        try {
            exercise(focusWindow = true, isFinishedSetup = true, activityClass = PressedMessageHost::class.java, useStartupAccounts = true) {
                check(host.window.decorView.isAttachedToWindow && !host.window.decorView.isHardwareAccelerated) {
                    "Synthetic software activity did not receive a software window"
                }
                block()
            }
        } finally {
            pm.addOrUpdateActivity(registered)
        }
    }

    private fun Session.checkUnusedInboxStage(changedRow: Boolean) {
        val theme = app.smallthings.email.android.provider.TbThemeProvider()
        host.setTheme(theme.appThemeResourceId)
        host.window.decorView.context.setTheme(theme.appThemeResourceId)
        loadKoinModules(module {
            single<app.smallthings.email.legacy.controller.MessagingController> { mock() }
            single<ContactPictureLoader> { mock() }
            single<ThemeProvider> { theme }
        })
        val koin = org.koin.core.context.GlobalContext.get()
        val opened = koin.get<app.smallthings.email.legacy.mailstore.LocalStoreProvider>()
        val local = opened.getInstance(account.id)
        val folderId = local.createLocalFolder("Swipe QA", app.smallthings.email.legacy.mail.FolderType.REGULAR)
        val store = koin.get<app.smallthings.email.compat.legacy.mailstore.MessageStoreManager>().getMessageStore(account.id)
        val creator = koin.get<app.smallthings.email.legacy.mailstore.SaveMessageDataCreator>()
        val options = HtmlSettings(useDarkMode = false, useFixedWidthFont = false)
        val settings = mock<app.smallthings.email.feature.mail.message.reader.api.html.MessageReaderHtmlSettingsProvider>()
        whenever(settings.create()).thenReturn(options)
        val processors = mock<app.smallthings.email.legacy.message.html.HtmlProcessorFactory>()
        whenever(processors.create(options)).thenReturn(app.smallthings.email.compat.html.cleaner.HtmlProcessor(setOf("reader"),
            object : app.smallthings.email.compat.html.cleaner.HtmlHeadProvider { override val headHtml = "" }))
        val extractors = app.smallthings.email.legacy.mailstore.MessageViewInfoExtractorFactory(
            koin.get(), processors, app.smallthings.email.legacy.UiTestCoreResourceProvider())
        val accounts = koin.get<LegacyAccountManager>()
        val factory = MessageLoaderHelperFactory(extractors, settings, mock(), accounts, opened)

        fun saveLocal(uid: String, name: String): LocalMessage {
            val stream = checkNotNull(javaClass.getResourceAsStream("/reader/swipe/$name.gz"))
            val mime = java.util.zip.GZIPInputStream(stream).use { MimeMessage.parseMimeMessage(it, false) }
            store.saveRemoteMessage(folderId, uid, creator.createSaveMessageData(mime, app.smallthings.email.legacy.mail.MessageDownloadState.FULL))
            val folder = local.getFolder(folderId)
            return checkNotNull(folder.getReaderMessage(uid)).also { check(folder.fetchReaderBody(it)) }
        }
        val originUid = "reader-qa-plain"
        val destUid = "reader-qa-recovery-c4938e2e-c1fc-486c-959d-45ada2c5206a"
        val originMail = saveLocal(originUid, "qa-plain.eml")
        val destMail = saveLocal(destUid, "qa-deployment.eml")
        val mailRows = indexedForecastRow().copy(account=account,folderId=folderId)
        val origin = mailRows.copy(messageUid=originUid, uniqueId=43, databaseId=originMail.databaseId)
        val target = mailRows.copy(messageUid=destUid, uniqueId=44, databaseId=destMail.databaseId)
        val publication = MessageListInfo(listOf(target, origin), false, false, false, false)
        val mailbox = mock<app.smallthings.email.legacy.ui.messagelist.MessageListViewModel>()
        val published = androidx.lifecycle.MutableLiveData(publication)
        whenever(mailbox.getMessageListLiveData()).thenReturn(published)
        host.setContentView(R.layout.message_list)
        val slot = host.findViewById<android.widget.ViewAnimator>(R.id.container)
        val pane = host.findViewById<View>(R.id.message_view_container)
        val parent = MessageViewContainerFragment.newInstance(origin.messageReference, true)
        val pool = (host as PressedMessageHost).readerBodyPool
        val stage = host.findViewById<FrameLayout>(R.id.reader_pressed_document_stage)
        advance(80)
        check(stage.isAttachedToWindow && stage.visibility == View.INVISIBLE)
        val generation = app.smallthings.email.compat.html.cleaner.ReaderHtmlCache.shared.currentGeneration()
        val originDocument = checkNotNull(runBlocking { factory.neighborDocument(origin.messageReference,origin.databaseId,generation) })
        val destination = checkNotNull(runBlocking { factory.neighborDocument(target.messageReference,target.databaseId,generation) })
        val policy = checkNotNull(originDocument.imagePolicy)
        val destPolicy = checkNotNull(destination.imagePolicy)
        check(destination.bodyStamp != null && !destPolicy.hasExternalImages && "Deployment is ready" in destination.html)
        runBlocking { whenever(loaderFactory.neighborDocument(target.messageReference,target.databaseId,generation)).thenReturn(destination) }
        whenever(loaderFactory.currentPressedAccount(destPolicy)).thenReturn(account)
        val config = mock<WebViewConfigProvider>()
        whenever(config.createForMessageView()).thenReturn(app.smallthings.email.legacy.view.WebViewConfig(false,false,100))
        whenever(loaderFactory.currentPressedAccount(policy)).thenReturn(account)
        val press = PressedReaderDocument(pool,origin,generation)
        pool.warm()
        press.stage(stage,stage.width,stage.height,originDocument.html,policy,config)
        val held = stage.getChildAt(0) as NativeMessageBodyView
        check(press.hasLease && pool.pressedDocument === press && !held.isShown)
        val initial = app.smallthings.email.legacy.ui.message.LocalMessageLoader.InitialRead(generation) { originMail }
        whenever(loaderFactory.selectedReaderRead(eq(origin.messageReference), eq(generation), any(), anyOrNull(), any()))
            .thenReturn(initial)
        // Home establishes the selected preparation before transferring the press; otherwise initial page publication retires it.
        parent.startSelectedMessageLoad(origin.messageReference, kotlinx.coroutines.CompletableDeferred(generation))
        parent.holdPressedRenderer(press)
        parent.setViewModel(mailbox)
        val manager = host.supportFragmentManager
        val backEntry = "pressed-message"
        manager.beginTransaction().replace(pane.id, parent)
            .setMaxLifecycle(parent, Lifecycle.State.STARTED)
            .addToBackStack(backEntry).commit()
        manager.executePendingTransactions()
        parent.isActive = true
        slot.displayedChild = 1
        advance(80)
        val checked = ReflectionHelpers.getField<Set<NativeMessageBodyView>>(pool, "checkedOut")
        fun showOrigin(): NativeMessageBodyView {
            val page = parent.childFragmentManager.fragments.filterIsInstance<MessageViewFragment>().single { it.messageReference == origin.messageReference }
            check(!page.isResumed)
            val callback = ReflectionHelpers.getField<MessageLoaderHelper.MessageLoaderCallbacks>(page, "messageLoaderCallbacks")
            callback.onMessageDataLoadFinished(originMail)
            val info = extractors.create(options).forHtmlDisplayOnly().extractMessageForView(originMail, null, false)
            check(info.text == originDocument.html)
            callback.onMessageViewInfoLoadFinished(info)
            // Both genuine loader callbacks completed at STARTED. The selected page resumes afterwards.
            manager.beginTransaction().setMaxLifecycle(parent, Lifecycle.State.RESUMED).commitNow()
            val root = page.requireView() as ViewGroup
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
            while (System.nanoTime() < end) {
                advance(32)
                val body = root.findViewById<NativeMessageBodyView>(R.id.message_content)
                if (body != null && body.isShown && body.descendants.filterIsInstance<TextView>().any {
                        "The first paragraph" in it.text.toString() && it.width > 0 && it.getGlobalVisibleRect(Rect())
                    }) return body
                Thread.sleep(3)
            }
            error("Selected body did not produce its text")
        }
        try {
            val current = showOrigin()
            val currentPage = checkNotNull(parent.readerForMcpFormat())
            val root = currentPage.requireView() as ViewGroup
            val label = current.descendants.filterIsInstance<TextView>().first { "The first paragraph" in it.text }
            val selection = android.os.Bundle().apply {
                putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, 3)
            }
            val scroll = root.findViewById<View>(R.id.message_scrollview)
            check(current !== held && stage.getChildAt(0) === held && pool.pressedDocument === press && parent.pressedRenderer === press)
            check(checked.size == 2 && held in checked && current in checked && !pool.hasReady && !pool.canWarmForSwipe)
            val decor = host.window.decorView
            // The activity fixture pauses Choreographer. Render the attached window and drain its posted frame completion.
            repeat(3) {
                if (!currentPage.bodyPresented) {
                    decor.invalidate()
                    advance(32)
                }
                if (!currentPage.bodyPresented && !current.isHardwareAccelerated) {
                    val observer = decor.viewTreeObserver
                    if (!observer.dispatchOnPreDraw()) {
                        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
                        try {
                            observer.dispatchOnDraw()
                            decor.draw(Canvas(bitmap))
                        } finally {
                            bitmap.recycle()
                        }
                        advance(32)
                    }
                }
            }
            check(currentPage.bodyPresented && label.isShown && label.getGlobalVisibleRect(Rect()))
            var adjacent: MessageViewFragment? = null
            fun attachedAdjacent(): MessageViewFragment? =
                parent.childFragmentManager.fragments.filterIsInstance<MessageViewFragment>().singleOrNull {
                    val window = it.view
                    it.messageReference == target.messageReference && window != null && window.isAttachedToWindow &&
                        window.isLaidOut && !window.isLayoutRequested && window.width > 0 && window.height > 0
                }
            // Initial selected-body presentation requests offscreenPageLimit=1. Let its RecyclerView perform that layout.
            if (changedRow) {
                published.value = MessageListInfo(listOf(target, origin.copy(databaseId = origin.databaseId + 101)), false, false, false, false)
            }
            advance(48)
            for (frame in 1..12) {
                adjacent = attachedAdjacent()
                if (adjacent != null) break
                advance(16)
            }
            val dest = checkNotNull(adjacent) { "The pager never laid out its adjacent destination" }
            fun hiddenLeaseAvailable() = current !== held && stage.childCount == 1 && stage.getChildAt(0) === held &&
                !held.isShown && pool.pressedDocument === press && parent.pressedRenderer === press &&
                checked.size == 2 && held in checked && current in checked && !pool.hasReady && !pool.canWarmForSwipe
            fun ownsOrigin() = parent.readerForMcpFormat() === currentPage && currentPage.bodyPresented &&
                label.isAttachedToWindow && label.isShown && label.getGlobalVisibleRect(Rect()) && current.parent != null
            check(ownsOrigin() && hiddenLeaseAvailable() && !dest.readerLoadStarted && !dest.requireView().hasFocus())
            val observed = checkNotNull(published.value).messageListItems.single { it.messageReference == origin.messageReference }
            check(observed.account === origin.account && observed.databaseId == (if (changedRow) origin.databaseId + 101 else origin.databaseId))
            check(label.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_SELECTION, selection))
            val oldScroll = scroll.scrollY
            val receiver = parent.requireView() as ViewGroup
            val t = SystemClock.uptimeMillis()
            val x = receiver.width * .25f
            val y = receiver.height * .5f
            fun pointer(action: Int, dx: Float) {
                val event = android.view.MotionEvent.obtain(t, SystemClock.uptimeMillis(), action, x + dx, y, 0)
                event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                try { receiver.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            repeat(2) { attempt ->
                check(ownsOrigin() && attachedAdjacent() === dest && !dest.readerLoadStarted && (attempt != 0 || hiddenLeaseAvailable()))
                check(label.selectionStart == 0 && label.selectionEnd == 3 && scroll.scrollY == oldScroll)
                pointer(android.view.MotionEvent.ACTION_DOWN, 0f)
                advance(16)
                pointer(android.view.MotionEvent.ACTION_MOVE, receiver.width * .17f)
                check(parent.isSwipeTarget(target.messageReference) && !dest.readerLoadStarted)
                if (changedRow) {
                    assertThat(held in checked && parent.pressedRenderer === press && stage.getChildAt(0) === held).isTrue()
                } else {
                    assertThat(parent.pressedRenderer == null && pool.pressedDocument == null && stage.childCount == 0).isTrue()
                    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
                    fun hasActualNotice() = held.committedPreview != null && held.isAttachedToWindow && held.isShown &&
                        (dest.requireView() as ViewGroup).descendants.any { it === held } &&
                        held.descendants.filterIsInstance<TextView>().any { it.isLaidOut && it.width > 0 && "Deployment is ready" in it.text }
                    while (!hasActualNotice() && System.nanoTime() < end) {
                        advance(16)
                        Thread.sleep(3)
                    }
                    assertThat(hasActualNotice() && held in checked && !dest.readerLoadStarted).isTrue()
                    assertThat(checkNotNull(local.getFolder(folderId).getMessage(destUid)).isSet(Flag.SEEN)).isFalse()
                }
                assertThat(current in checked && checked.size <= 2).isTrue()
                // Crossing the DOWN position reverses intent. The opposite neighbor is absent in this two-row mailbox.
                if (attempt == 1) {
                    pointer(android.view.MotionEvent.ACTION_MOVE, -receiver.width * .15f)
                    assertThat(parent.isSwipeTarget(target.messageReference)).isFalse()
                }
                pointer(android.view.MotionEvent.ACTION_CANCEL, 0f)
                advance(32)
                assertThat(parent.isSwipeTarget(target.messageReference)).isFalse()
                assertThat(label.isAttachedToWindow && label.isShown && current.parent != null && currentPage === parent.readerForMcpFormat()).isTrue()
                assertThat(label.selectionStart).isEqualTo(0)
                assertThat(label.selectionEnd).isEqualTo(3)
                assertThat(scroll.scrollY).isEqualTo(oldScroll)
            }
            host.onBackPressedDispatcher.onBackPressed()
            manager.executePendingTransactions()
            advance(32)
            assertThat(parent.isAdded).isFalse()
            assertThat(stage.childCount).isEqualTo(0)
            assertThat(pool.pressedDocument == null && !held.isAttachedToWindow && !current.isAttachedToWindow).isTrue()
        } finally {
            if (parent.isAdded) manager.popBackStackImmediate(backEntry, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
            pool.close()
        }
    }

    private fun Session.indexedForecastRow() = MessageListItem(account = account, subject = "Old", threadCount = 1,
            messageDate = 0L, internalDate = 0L, displayName = "Stored correspondent", displayAddress = null,
            displayMessageDateTime = "", previewText = "Old", isMessageEncrypted = false, isRead = false,
            isStarred = false, isAnswered = false, isForwarded = false, hasAttachments = false, uniqueId = 42L,
            folderId = reference.folderId, messageUid = reference.uid, databaseId = 317L, threadRoot = 0L, contactColor = 0,
        )

    private fun Session.checkHeldRowWithHostProvider(mode: HeldRowCase, checkAdoptionContention: Boolean) {
        // LegacyUiTestApp does not include the app's theme resource provider.
        loadKoinModules(module {
            single<ThemeProvider> {
                object : ThemeProvider {
                    override val appThemeResourceId = ThemeR.style.Theme2_Main_DayNight
                    override val appLightThemeResourceId = ThemeR.style.Theme2_Main_Light
                    override val appDarkThemeResourceId = ThemeR.style.Theme2_Main_Dark
                    override val dialogThemeResourceId = android.R.style.Theme_Material_Light_Dialog
                    override val translucentDialogThemeResourceId = dialogThemeResourceId
                }
            }
        })
        // Resolve the real configuration before launching a coroutine so fixture DI failures are direct.
        val readerConfig = org.koin.core.context.GlobalContext.get().get<WebViewConfigProvider>()
        readerConfig.createForMessageView()
        val pool = ReaderBodyPool(host)
        val context = object : android.content.ContextWrapper(host), ReaderBodyPool.Owner {
            override val readerBodyPool = pool
        }
        val root = FrameLayout(context)
        (top.parent as android.view.ViewGroup).removeView(top)
        root.addView(top)
        host.setContentView(root)
        root.layout(0, 0, 320, 480)
        top.renderPlainFormat = false
        top.isSelectedReader = { false }
        val parent = mock<MessageViewContainerFragment>()
        whenever(parent.isActive).thenReturn(true)
        whenever(parent.isSwipeTarget(reference)).thenReturn(true)
        whenever(parent.messageReference).thenReturn(MessageReference(reference.accountId, reference.folderId, "origin"))
        val page = spy(reader)
        doReturn(root).whenever(page).view
        doReturn(parent).whenever(page).parentFragment
        doReturn(host).whenever(page).viewLifecycleOwner
        fun row(id: Long, title: String, encrypted: Boolean = false): MessageListItem {
            val item = mock<MessageListItem>()
            whenever(item.messageReference).thenReturn(reference)
            whenever(item.account).thenReturn(account)
            whenever(item.uniqueId).thenReturn(17L)
            whenever(item.databaseId).thenReturn(id)
            whenever(item.folderId).thenReturn(reference.folderId)
            whenever(item.threadCount).thenReturn(1)
            whenever(item.displayName).thenReturn("Stored correspondent")
            whenever(item.subject).thenReturn(title)
            whenever(item.previewText).thenReturn(title)
            whenever(item.isMessageEncrypted).thenReturn(encrypted)
            return item
        }
        fun info(item: MessageListItem) = MessageListInfo(listOf(item), false, false, false, false)
        val generation = app.smallthings.email.compat.html.cleaner.ReaderHtmlCache.shared.currentGeneration()
        val directed = mode in setOf(HeldRowCase.DIRECTED_MISSING_SPARE, HeldRowCase.DIRECTED_CANCEL,
            HeldRowCase.DIRECTED_TRIM, HeldRowCase.DIRECTED_PICTURES)
        val policy = PreparedReaderImagePolicy(
            reference, 317L, 71L, generation, HtmlSettings(useDarkMode = false, useFixedWidthFont = false),
            ShowPictures.NEVER, !directed || mode == HeldRowCase.DIRECTED_PICTURES,
        )
        val contentMarker = "held-replacement-body"
        val claimedPolicy = mode == HeldRowCase.CLAIM_POLICY_BEFORE_ENVELOPE || mode == HeldRowCase.CLAIM_POLICY_AFTER_ENVELOPE
        val image = if (claimedPolicy) "<img src='https://fixture.invalid/claimed.png'>" else ""
        val paragraph = "<p>$contentMarker</p>$image"
        val html = if (mode == HeldRowCase.RAW_FRAGMENT) paragraph else
            "<html><head></head><body>$paragraph</body></html>"
        val storedStamp = mock<app.smallthings.email.legacy.mailstore.LocalFolder.ReaderBodyStamp>()
        whenever(localMessage.readerBodyStamp).thenReturn(storedStamp)
        var reply = MessageLoaderHelperFactory.NeighborDocument(html, 71L, policy, bodyStamp = storedStamp)
        val finishRead = CompletableDeferred<Unit>()
        runBlocking {
            whenever(loaderFactory.neighborDocument(eq(reference), eq(317L), eq(generation))) doSuspendableAnswer {
                finishRead.await()
                reply
            }
        }
        whenever(loaderFactory.currentPressedAccount(policy)).thenReturn(account.takeUnless { mode == HeldRowCase.STALE_POLICY })
        val refreshCase = mode in setOf(HeldRowCase.LAYOUT_REFRESH, HeldRowCase.RESET_GENERATION, HeldRowCase.RESET_DOWN)
        val last = mode == HeldRowCase.LAST_OFFER
        val interior = mode == HeldRowCase.INTERIOR_PREVIOUS || mode == HeldRowCase.INTERIOR_NEXT
        val mountedList = interior || last || refreshCase || mode in setOf(HeldRowCase.LAYOUT_OFFER, HeldRowCase.LAYOUT_INPUT)
        val oldRow = if (mountedList || claimedPolicy) indexedForecastRow() else row(317L, "Old")
        val newRow = row(if (mode == HeldRowCase.REPLACED) 319L else 317L, "New", mode == HeldRowCase.ENCRYPTED)
        val slot = root.findViewById<FrameLayout>(R.id.reader_body_slot)
        var finalRow = newRow
        try {
            val exhaustViewport = mode in setOf(
                HeldRowCase.HELD_RESTORE_SPACE, HeldRowCase.HELD_RETARGET_WITHOUT_SPACE,
                HeldRowCase.HELD_SELECT_WITHOUT_SPACE, HeldRowCase.HELD_INVALIDATE_WITHOUT_SPACE,
            )
            val hideAncestor = mode in setOf(
                HeldRowCase.HELD_RESTORE_VISIBILITY, HeldRowCase.HELD_RETARGET_WHILE_HIDDEN, HeldRowCase.HELD_INVALIDATE_WHILE_HIDDEN,
            )
            val headerHandoff = mode in setOf(HeldRowCase.SELECTED_HEADER_REPLACED_PART, HeldRowCase.SELECTED_HEADER_REPLACED_ROW,
                HeldRowCase.SELECTED_HEADER_REVISED_BODY, HeldRowCase.SELECTED_HEADER_UNPROVEN_BODY)
            if (directed || exhaustViewport || hideAncestor || headerHandoff || mode in setOf(HeldRowCase.HELD_HEIGHT, HeldRowCase.HELD_FENCE, HeldRowCase.HELD_REVERT_AFTER_REVEAL)) {
                // Install the native envelope before direction is known. This exercises ordinary held admission.
                whenever(parent.isSwipeTarget(reference)).thenReturn(false)
                page.refreshLoadingHeader(info(oldRow))
                top.setCompactActions(true)
                fun traverse() {
                    val exact = View.MeasureSpec.EXACTLY
                    root.measure(View.MeasureSpec.makeMeasureSpec(320, exact), View.MeasureSpec.makeMeasureSpec(1600, exact))
                    root.layout(0, 0, 320, 1600)
                    slot.viewTreeObserver.dispatchOnPreDraw()
                }
                traverse()
                val viewport = top.findViewById<View>(R.id.message_scrollview)
                val footer = top.getChildAt(top.indexOfChild(viewport) + 1)
                assertTrue(footer.height > 0 && footer.findViewById<View>(R.id.reader_footer_reply).isShown)
                val cover = slot.findViewById<TextView>(R.id.reader_pending_body_cover)
                fun rect(v: View) = android.graphics.Rect(0, 0, v.width, v.height).also {
                    root.offsetDescendantRectToMyCoords(v, it)
                }
                fun resizeFooter() {
                    val before = rect(viewport)
                    val bodyTop = rect(slot).top
                    val oldHeight = footer.height
                    footer.layoutParams = footer.layoutParams.apply { height = oldHeight + 48 }
                    traverse()
                    assertEquals(oldHeight + 48, footer.height)
                    assertEquals(before.bottom - 48, rect(viewport).bottom)
                    assertEquals(rect(footer).top, rect(viewport).bottom)
                    assertEquals(bodyTop, rect(slot).top)
                    assertEquals(1600, root.height)
                }
                if (directed) {
                    val origin = pool.acquire(context)
                    try {
                        assertThat(pool.hasReady).isFalse()
                        assertThat(pool.canWarmForSwipe).isTrue()
                        whenever(parent.isSwipeTarget(reference)).thenReturn(true)
                        assertThat(page.prepareSwipeDocument()).isTrue()
                        advance(16)
                        runBlocking { verify(loaderFactory).neighborDocument(eq(reference), eq(317L), eq(generation)) }
                        assertThat(pool.canWarmForSwipe).isTrue()
                        if (mode == HeldRowCase.DIRECTED_CANCEL) {
                            whenever(parent.isSwipeTarget(reference)).thenReturn(false)
                            page.retireSwipeDocument()
                        }
                        if (mode == HeldRowCase.DIRECTED_TRIM) pool.trim()
                        finishRead.complete(Unit)
                        advance(16)
                        traverse()
                        traverse()
                        val active = (0 until slot.childCount).map(slot::getChildAt).filterIsInstance<NativeMessageBodyView>()
                        if (mode == HeldRowCase.DIRECTED_MISSING_SPARE) {
                            val body = active.single()
                            assertThat(body.allowsPictures).isFalse()
                            val submitted = checkNotNull(body.submission())
                            assertThat(submitted.html).isEqualTo(html)
                            submitted.finish()
                            val fences = org.robolectric.shadow.api.Shadow.extract<DelayedViewportFence>(body).callbacks
                            checkNotNull(fences.removeFirstOrNull()).invoke()
                            assertThat(body.isShown).isTrue()
                            assertThat(body.importantForAccessibility).isEqualTo(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
                            assertThat(pool.canWarmForSwipe).isFalse()
                            assertThat(page.readerLoadStarted).isFalse()
                        } else {
                            assertThat(active.isEmpty()).isTrue()
                            assertThat(pool.hasReady).isFalse()
                        }
                    } finally {
                        pool.release(origin)
                    }
                    return
                }
                pool.warm()
                val spare = checkNotNull(ReflectionHelpers.getField<NativeMessageBodyView?>(pool, "spare"))
                whenever(parent.isSwipeTarget(reference)).thenReturn(true)
                assertTrue(page.prepareSwipeDocument())
                advance(16)
                runBlocking { verify(loaderFactory).neighborDocument(eq(reference), eq(317L), eq(generation)) }
                assertTrue(pool.hasReady)
                traverse()
                resizeFooter()
                finishRead.complete(Unit)
                shadowOf(Looper.getMainLooper()).idle()
                traverse()
                traverse()
                assertSame(slot, spare.parent)
                assertFalse(spare.allowsPictures)
                val first = checkNotNull(spare.submission())
                assertTrue(first.html.contains(contentMarker))
                if (mode == HeldRowCase.HELD_HEIGHT) assertEquals(html, first.html)
                val frames = org.robolectric.shadow.api.Shadow.extract<DelayedViewportFence>(spare).callbacks
                if (headerHandoff) {
                    first.finish()
                    val heldFence = checkNotNull(frames.removeFirstOrNull())
                    heldFence.invoke()
                    assertTrue(spare.isShown)
                    assertTrue(slot.indexOfChild(spare) > slot.indexOfChild(cover))
                    assertFalse(spare.allowsPictures)
                    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, spare.importantForAccessibility)
                    assertFalse(spare.isFocusable)
                    whenever(parent.messageReference).thenReturn(reference)
                    top.isSelectedReader = { true }
                    page.onReaderSelected()
                    assertTrue(page.readerLoadStarted)
                    assertSame(slot, spare.parent)
                    assertTrue(spare.isShown)

                    // Exercise the native header bind used by onMessageDataLoadFinished while decode is pending.
                    fun bindHeader(local: LocalMessage) {
                        ReflectionHelpers.setField(page, "message", local)
                        ReflectionHelpers.callInstanceMethod<Unit>(page, "displayHeaderForLoadingMessage",
                            ReflectionHelpers.ClassParameter.from(LocalMessage::class.java, local))
                        top.setToLoadingState()
                    }
                    whenever(localMessage.makeMessageReference()).thenReturn(reference)
                    val heldDatabaseId = oldRow.databaseId
                    whenever(localMessage.databaseId).thenReturn(heldDatabaseId)
                    whenever(localMessage.messagePartId).thenReturn(reply.messagePartId)
                    bindHeader(localMessage)
                    assertSame("Matching authoritative header keeps its fenced lease", slot, spare.parent)
                    assertTrue(spare.isShown)
                    assertEquals(first, spare.submission())

                    val changedRow = mode == HeldRowCase.SELECTED_HEADER_REPLACED_ROW
                    val replacementDatabaseId = if (changedRow) 319L else heldDatabaseId
                    val partId = if (mode == HeldRowCase.SELECTED_HEADER_REPLACED_PART) 72L else reply.messagePartId
                    val replacementStamp = when (mode) {
                        HeldRowCase.SELECTED_HEADER_REVISED_BODY -> mock<app.smallthings.email.legacy.mailstore.LocalFolder.ReaderBodyStamp>()
                        HeldRowCase.SELECTED_HEADER_UNPROVEN_BODY -> null
                        else -> storedStamp
                    }
                    val replacement = mock<LocalMessage> {
                        on { subject }.thenReturn("Updated authoritative header")
                        on { makeMessageReference() }.thenReturn(reference)
                        on { databaseId }.thenReturn(replacementDatabaseId)
                        on { messagePartId }.thenReturn(partId)
                        on { readerBodyStamp }.thenReturn(replacementStamp)
                    }
                    var headerBound = false
                    whenever(top.messageHeaderView.populate(same(replacement), same(account), any(), any(), any())).thenAnswer {
                        assertNotSame("Replacement header must never be populated over the old body", slot, spare.parent)
                        headerBound = true
                        null
                    }
                    bindHeader(replacement)
                    assertTrue(headerBound)
                    heldFence.invoke()
                    assertNotSame("An old body must leave the selected slot before replacement decode", slot, spare.parent)
                    assertFalse(page.holdsSwipeRenderer)
                    assertTrue(cover.isShown)
                    assertTrue(cover.text.isNullOrEmpty())
                    assertEquals(0, animator.displayedChild)
                    return
                }
                if (hideAncestor) {
                    val originalViewport = rect(viewport)
                    val originalSlot = rect(slot)
                    assertTrue(slot.isShown && slot.width > 0 && viewport.height > slot.top)
                    first.finish()
                    val firstFence = checkNotNull(frames.removeFirstOrNull())
                    top.visibility = View.INVISIBLE
                    firstFence.invoke()
                    repeat(5) { traverse() }
                    val parked = ReflectionHelpers.getField<Any?>(page, "heldViewportTraversal")
                    if (mode != HeldRowCase.HELD_RESTORE_VISIBILITY) {
                        assertNotNull("Cancellation control must start with the hidden reader wait armed", parked)
                    }
                    assertNull("Hidden reader must not drive another frame",
                        parked?.let { ReflectionHelpers.getField<Any?>(it, "frame") })
                    slot.viewTreeObserver.dispatchOnPreDraw()
                    assertSame(parked, ReflectionHelpers.getField<Any?>(page, "heldViewportTraversal"))
                    assertTrue(frames.isEmpty())
                    assertEquals(View.INVISIBLE, spare.visibility)
                    assertEquals(View.VISIBLE, cover.visibility)
                    when (mode) {
                        HeldRowCase.HELD_RETARGET_WHILE_HIDDEN -> {
                            whenever(parent.isSwipeTarget(reference)).thenReturn(false)
                            page.retireSwipeDocument()
                        }
                        HeldRowCase.HELD_INVALIDATE_WHILE_HIDDEN -> {
                            app.smallthings.email.compat.html.cleaner.ReaderHtmlCache.shared.clear()
                            slot.viewTreeObserver.dispatchOnPreDraw()
                        }
                        else -> Unit
                    }
                    if (mode != HeldRowCase.HELD_RESTORE_VISIBILITY) {
                        assertNull("Stale wait must be disarmed before the ancestor becomes visible",
                            ReflectionHelpers.getField<Any?>(page, "heldViewportTraversal"))
                    }
                    top.visibility = View.VISIBLE
                    traverse()
                    assertEquals(originalViewport, rect(viewport))
                    if (mode != HeldRowCase.HELD_RESTORE_VISIBILITY) {
                        assertNull(ReflectionHelpers.getField<Any?>(page, "heldViewportTraversal"))
                        assertTrue(frames.isEmpty())
                        return
                    }
                    assertEquals(originalSlot, rect(slot))
                    assertSame(slot, spare.parent)
                    assertEquals(first, spare.submission())
                    runBlocking { verify(loaderFactory, times(1)).neighborDocument(eq(reference), eq(317L), eq(generation)) }
                    assertTrue(cover.isShown)
                    assertEquals(View.INVISIBLE, spare.visibility)
                    checkNotNull(frames.removeFirstOrNull()) { "Restored visible viewport must request a fresh fence" }.invoke()
                    assertEquals(View.VISIBLE, spare.visibility)
                    assertEquals(View.INVISIBLE, cover.visibility)
                    return
                }
                if (exhaustViewport || mode == HeldRowCase.HELD_REVERT_AFTER_REVEAL) {
                    first.finish()
                    checkNotNull(frames.removeFirstOrNull()).invoke()
                    assertEquals(View.VISIBLE, spare.visibility)
                    fun relayoutFooter(height: Int) {
                        footer.layoutParams = footer.layoutParams.apply { this.height = height }
                        val exact = View.MeasureSpec.EXACTLY
                        root.measure(View.MeasureSpec.makeMeasureSpec(320, exact), View.MeasureSpec.makeMeasureSpec(1600, exact))
                        root.layout(0, 0, 320, 1600)
                    }
                    val initialHeight = footer.height
                    relayoutFooter(if (exhaustViewport) root.height else initialHeight - 48)
                    assertEquals(View.INVISIBLE, spare.visibility)
                    assertTrue(cover.isShown)
                    if (exhaustViewport) {
                        assertTrue(viewport.height <= slot.top)
                        repeat(5) { slot.viewTreeObserver.dispatchOnPreDraw() }
                        assertTrue(frames.isEmpty())
                        val pending = ReflectionHelpers.getField<Any?>(page, "heldViewportTraversal")
                        assertNull("No self-scheduled pre-draw while the viewport has no room",
                            pending?.let { ReflectionHelpers.getField<Any?>(it, "frame") })
                    }
                    when (mode) {
                        HeldRowCase.HELD_INVALIDATE_WITHOUT_SPACE ->
                            app.smallthings.email.compat.html.cleaner.ReaderHtmlCache.shared.clear()
                        HeldRowCase.HELD_RETARGET_WITHOUT_SPACE -> {
                            whenever(parent.isSwipeTarget(reference)).thenReturn(false)
                            page.retireSwipeDocument()
                        }
                        HeldRowCase.HELD_SELECT_WITHOUT_SPACE -> {
                            whenever(parent.messageReference).thenReturn(reference)
                            top.isSelectedReader = { true }
                            page.onReaderSelected()
                            assertTrue(page.readerLoadStarted)
                            assertSame("The selected loader can still adopt this renderer", slot, spare.parent)
                        }
                        else -> Unit
                    }
                    relayoutFooter(initialHeight)
                    if (exhaustViewport && mode != HeldRowCase.HELD_RESTORE_SPACE) {
                        // Selection/retirement cancel immediately. Invalidation cancels at this actual bounds change.
                        assertNull(ReflectionHelpers.getField<Any?>(page, "heldViewportTraversal"))
                        slot.viewTreeObserver.dispatchOnPreDraw()
                        assertNull(ReflectionHelpers.getField<Any?>(page, "heldViewportTraversal"))
                        assertTrue(frames.isEmpty())
                        return
                    }
                    slot.viewTreeObserver.dispatchOnPreDraw()
                    assertEquals(first, spare.submission())
                    val restoredFence = checkNotNull(frames.removeFirstOrNull())
                    assertTrue(cover.isShown)
                    restoredFence.invoke()
                    assertEquals(View.VISIBLE, spare.visibility)
                    assertEquals(View.INVISIBLE, cover.visibility)
                    return
                }
                if (mode == HeldRowCase.HELD_HEIGHT) {
                    assertEquals("Ordinary held renderer must fit the post-read viewport",
                        rect(viewport).bottom - rect(slot).top, spare.measuredHeight)
                } else {
                    first.finish()
                    val oldFrame = checkNotNull(frames.removeFirstOrNull())
                    resizeFooter()
                    oldFrame.invoke()
                    assertEquals("Ordinary held frame must reject a completed footer resize", View.INVISIBLE, spare.visibility)
                    assertTrue(cover.isShown)
                    traverse()
                    traverse()
                    val replacement = checkNotNull(spare.submission())
                    assertFalse(first == replacement)
                    assertSame(slot, spare.parent)
                    assertEquals(rect(viewport).bottom - rect(slot).top, spare.measuredHeight)
                    replacement.finish()
                    checkNotNull(frames.removeFirstOrNull()).invoke()
                    checkNotNull(frames.removeFirstOrNull()).invoke()
                    assertEquals(View.VISIBLE, spare.visibility)
                    assertEquals(View.INVISIBLE, cover.visibility)
                    assertFalse(page.readerLoadStarted)

                    val priorBottom = rect(viewport).bottom
                    val priorTop = rect(slot).top
                    footer.layoutParams = footer.layoutParams.apply { height -= 48 }
                    traverse()
                    traverse()
                    assertEquals(priorBottom + 48, rect(viewport).bottom)
                    assertEquals(priorTop, rect(slot).top)
                    assertEquals(View.INVISIBLE, spare.visibility)
                    assertTrue(cover.isShown)
                    val expanded = checkNotNull(spare.submission())
                    assertFalse(replacement == expanded)
                    assertEquals(rect(viewport).bottom - rect(slot).top, spare.measuredHeight)
                    expanded.finish()
                    checkNotNull(frames.removeFirstOrNull()).invoke()
                    checkNotNull(frames.removeFirstOrNull()).invoke()
                    assertEquals(View.VISIBLE, spare.visibility)
                    assertEquals(View.INVISIBLE, cover.visibility)
                    traverse()
                    assertEquals(expanded, spare.submission())
                    page.retireSwipeDocument()
                    resizeFooter()
                    assertFalse(slot === spare.parent)
                    assertTrue(cover.isShown)
                }
                return
            }
            val mountedFooter = claimedPolicy || mode == HeldRowCase.FOOTER_HEIGHT || mode == HeldRowCase.FOOTER_FENCE
            if (mountedFooter || mountedList || mode in setOf(HeldRowCase.IDLE_READ, HeldRowCase.IDLE_CANCEL, HeldRowCase.IDLE_CLAIM, HeldRowCase.IDLE_DIRECT, HeldRowCase.IDLE_RESIZE, HeldRowCase.LAYOUT_OFFER, HeldRowCase.LAYOUT_INPUT, HeldRowCase.FENCE_RESIZE)) {
                whenever(parent.isSwipeTarget(reference)).thenReturn(false)
                page.refreshLoadingHeader(info(oldRow))
                val exact = View.MeasureSpec.EXACTLY
                val paneHeight = if (mountedFooter) 1600 else 480
                if (mountedFooter) top.setCompactActions(true)
                fun traverse(width: Int) {
                    root.measure(View.MeasureSpec.makeMeasureSpec(width, exact), View.MeasureSpec.makeMeasureSpec(paneHeight, exact))
                    root.layout(0, 0, width, paneHeight)
                }
                fun inPage(v: View) = android.graphics.Rect(0, 0, v.width, v.height).also {
                    root.offsetDescendantRectToMyCoords(v, it)
                }
                val viewport = root.findViewById<View>(R.id.message_scrollview)
                traverse(320)
                val footer = if (mountedFooter) {
                    top.getChildAt(top.indexOfChild(viewport) + 1).also {
                        assertTrue(it.height > 0 && it.findViewById<View>(R.id.reader_footer_reply).isShown)
                        assertEquals(inPage(viewport).bottom, inPage(it).top)
                    }
                } else null
                val cover = slot.findViewById<TextView>(R.id.reader_pending_body_cover)
                val bounds = android.graphics.Rect(slot.left, slot.top, slot.right, slot.bottom)
                pool.warm()
                val spare = checkNotNull(ReflectionHelpers.getField<NativeMessageBodyView?>(pool, "spare"))
                var refreshSubmitted: ((MessageListItem) -> Unit)? = null
                if (mountedList || claimedPolicy) {
                    val origin = MessageReference(reference.accountId, reference.folderId, "origin")
                    val container = spy(MessageViewContainerFragment())
                    val selected = mock<MessageViewFragment>()
                    whenever(selected.bodyPresented).thenReturn(true)
                    val fragments = mock<androidx.fragment.app.FragmentManager>()
                    whenever(fragments.findFragmentByTag("f41")).thenReturn(selected)
                    whenever(fragments.findFragmentByTag("f42")).thenReturn(page)
                    val pagerView = androidx.viewpager2.widget.ViewPager2(host)
                    val adapterType = MessageViewContainerFragment::class.java.declaredClasses.single { it.simpleName == "MessageViewContainerAdapter" }
                    val adapter = adapterType.declaredConstructors.single().apply { isAccessible = true }
                        .newInstance(reader, false, MessageReaderFragmentIds())
                    val other = MessageReference(origin.accountId, origin.folderId, "other")
                    val otherPage = mock<MessageViewFragment>()
                    fun <T> inPagerOrder(selected: T, complete: T, opposite: T): List<T> = when {
                        mode == HeldRowCase.INTERIOR_PREVIOUS -> listOf(complete, selected, opposite)
                        mode == HeldRowCase.INTERIOR_NEXT -> listOf(opposite, selected, complete)
                        last -> listOf(complete, selected)
                        else -> listOf(selected, complete)
                    }
                    val pages = inPagerOrder(MessageReaderPage(origin, 41L), MessageReaderPage(reference, 42L), MessageReaderPage(other, 43L))
                    ReflectionHelpers.setField(adapter, "mailbox", MessageReaderMailbox(pages))
                    if (last || interior) ReflectionHelpers.setField(pagerView, "mCurrentItem", 1)
                    ReflectionHelpers.setField(container, "mountedAdapter", adapter)
                    ReflectionHelpers.setField(container, "isActive", true)
                    ReflectionHelpers.setField(container, "messageReference", origin)
                    ReflectionHelpers.setField(container, "viewStateRestored", true)
                    ReflectionHelpers.setField(container, "mountedPagerView", pagerView)
                    doReturn(true).whenever(container).isResumed
                    doReturn(fragments).whenever(container).childFragmentManager
                    doReturn(root).whenever(container).view
                    doReturn(root).whenever(container).readerSwipeScroll
                    val selectedRow = oldRow.copy(messageUid = origin.uid, uniqueId = 41L, databaseId = 316L)
                    val otherRow = oldRow.copy(messageUid = other.uid, uniqueId = 43L, databaseId = 318L)
                    val rows = inPagerOrder(selectedRow, oldRow, otherRow)
                    var latest = info(oldRow).copy(messageListItems = rows)
                    org.mockito.kotlin.doAnswer { latest }.whenever(container).currentMessageList
                    val listener = mock<MessageViewContainerFragment.MessageViewContainerListener>()
                    whenever(listener.listOwnsPressedDocument(reference)).thenReturn(true)
                    // The independent following-row HTML lookahead already belongs to the list in this fixture.
                    if (interior) whenever(listener.listOwnsPressedDocument(other)).thenReturn(true)
                    ReflectionHelpers.setField(container, "fragmentListener", listener)
                    ReflectionHelpers.setField(container, "pager", mock<MessageReaderPager>())
                    doReturn(listOf(selected, page)).whenever(fragments).fragments
                    refreshSubmitted = { refreshed ->
                        latest = latest.copy(messageListItems = listOf(refreshed))
                        container.onReaderListChanged(latest)
                    }
                    val home = mock<app.smallthings.email.legacy.activity.MessageHomeActivity>()
                    doReturn(home).whenever(container).activity
                    whenever(home.permitsIdleNextPreview(same(container), eq(false), any())).thenReturn(true)
                    org.mockito.kotlin.doAnswer { container.requestIdleNextPreview(); Unit }
                        .whenever(home).requestReaderSwipeSpare(container)
                    doReturn(container).whenever(page).parentFragment
                    root.requestLayout()
                    if (interior) {
                        whenever(fragments.findFragmentByTag("f43")).thenReturn(otherPage)
                        whenever(otherPage.ownsSwipeReference(other)).thenReturn(true)
                        ReflectionHelpers.setField(page, "pendingEnvelopeHasBody", true)
                        ReflectionHelpers.setField(page, "pendingEnvelopeGeneration", generation)
                        assertEquals(true, page.idleEnvelopeHasBody(oldRow))
                        assertNull("An equal replacement row has no verified envelope", page.idleEnvelopeHasBody(oldRow.copy()))
                        fun assertNoForecast(reason: String) {
                            container.requestIdleNextPreview()
                            assertNull(reason, ReflectionHelpers.getField<Any?>(container, "pendingPreviewLayout"))
                            assertNull(reason, ReflectionHelpers.getField<Any?>(container, "idleNextPage"))
                            assertSame(spare, ReflectionHelpers.getField<NativeMessageBodyView?>(pool, "spare"))
                            runBlocking { verify(loaderFactory, never()).neighborDocument(any(), any(), any()) }
                        }
                        whenever(otherPage.idleEnvelopeHasBody(otherRow)).thenReturn(null)
                        assertNoForecast("An unknown opposite envelope is still a possible swipe")
                        whenever(otherPage.idleEnvelopeHasBody(otherRow)).thenReturn(true)
                        assertNoForecast("Two complete local neighbors must wait for the user's direction")
                        whenever(otherPage.idleEnvelopeHasBody(otherRow)).thenReturn(false)
                        ReflectionHelpers.setField(page, "pendingEnvelopeHasBody", false)
                        assertNoForecast("Two envelope-only neighbors do not issue a body read")
                        ReflectionHelpers.setField(page, "pendingEnvelopeHasBody", true)
                        whenever(otherPage.ownsSwipeReference(other)).thenReturn(false)
                        assertNoForecast("An unrelated mounted fragment cannot rule out the opposite row")
                        whenever(otherPage.ownsSwipeReference(other)).thenReturn(true)
                        ReflectionHelpers.setField(page, "pendingEnvelopeGeneration", generation - 1)
                        assertNoForecast("A retired generation cannot establish the only local body")
                        ReflectionHelpers.setField(page, "pendingEnvelopeGeneration", generation)
                        latest = latest.copy(messageListItems = rows.reversed())
                        assertNoForecast("A reordered publication cannot use old pager positions")
                        latest = latest.copy(messageListItems = rows.filter { it !== oldRow })
                        assertNoForecast("A removed neighbor cannot use its old page")
                        latest = latest.copy(messageListItems = rows)
                    }
                    container.prepareNextInFolder(origin)
                    assertEquals(1, pagerView.offscreenPageLimit)
                    assertNotNull(ReflectionHelpers.getField<Any?>(container, "pendingPreviewLayout"))
                    assertNull(ReflectionHelpers.getField<Any?>(page, "idleNext"))
                    if (mode == HeldRowCase.LAYOUT_INPUT) container.interruptIdleNextPreview(keepSubmitted = true)
                    root.measure(View.MeasureSpec.makeMeasureSpec(320, exact), View.MeasureSpec.makeMeasureSpec(paneHeight, exact))
                    root.layout(0, 0, 320, paneHeight)
                    root.viewTreeObserver.dispatchOnPreDraw()
                    assertNull(ReflectionHelpers.getField<Any?>(container, "pendingPreviewLayout"))
                    runBlocking { verify(loaderFactory, never()).neighborDocument(any(), any(), any()) }
                    assertSame(spare, ReflectionHelpers.getField<NativeMessageBodyView?>(pool, "spare"))
                    if (mode == HeldRowCase.LAYOUT_INPUT) {
                        assertNull(ReflectionHelpers.getField<Any?>(page, "idleNext"))
                        return
                    }
                    assertSame(page, ReflectionHelpers.getField<MessageViewFragment?>(container, "idleNextPage"))
                } else {
                    assertTrue(page.startIdleNextPreview { true })
                }
                val work = ReflectionHelpers.getField<Any>(page, "idleNext")
                fun drainPredictionIdle() {
                    val idle = ReflectionHelpers.getField<android.os.MessageQueue.IdleHandler>(work, "queued")
                    android.os.Looper.myQueue().removeIdleHandler(idle)
                    assertFalse(idle.queueIdle())
                }
                drainPredictionIdle()
                advance(16)
                if (mountedFooter) {
                    assertEquals("Owned decor traversal must preserve the forecast page width", 320, root.width)
                    assertEquals("Owned decor traversal must preserve the forecast page height", paneHeight, root.height)
                    assertEquals(paneHeight, root.measuredHeight)
                }
                runBlocking { verify(loaderFactory).neighborDocument(eq(reference), eq(317L), eq(generation)) }
                assertTrue(pool.hasReady)
                if (mode == HeldRowCase.IDLE_CANCEL) page.cancelIdleNextPreview()
                finishRead.complete(Unit)
                // Drain posted coroutine completion without manufacturing a gesture or a selected load.
                shadowOf(Looper.getMainLooper()).idle()
                val queued = ReflectionHelpers.getField<android.os.MessageQueue.IdleHandler?>(work, "queued")
                if (queued != null) drainPredictionIdle()
                if (mode == HeldRowCase.IDLE_READ) {
                    assertEquals(html, checkNotNull(spare.submission()).html)
                }
                assertEquals(bounds, android.graphics.Rect(slot.left, slot.top, slot.right, slot.bottom))
                assertTrue(cover.isShown)
                assertTrue(cover.text.isNullOrEmpty())
                assertFalse(page.readerLoadStarted)
                verify(parent, never()).publishPreparedImagePolicy(any())
                if (claimedPolicy) {
                    val container = page.parentFragment as MessageViewContainerFragment
                    fun deliverEnvelope(partId: Long) {
                        // Run the same page/parent replay as the successful bounded envelope callback.
                        ReflectionHelpers.setField(page, "pendingEnvelopePartId", partId)
                        container.bindPreparedImagePolicy(reference, page)
                    }
                    fun images() = checkNotNull(top.findViewById<NativeXmlButton>(R.id.reader_footer_images))
                    assertNull(ReflectionHelpers.getField<Any?>(container, "preparedImagePolicy"))
                    assertFalse(images().isShown)
                    val earlyEnvelope = mode == HeldRowCase.CLAIM_POLICY_AFTER_ENVELOPE
                    if (earlyEnvelope) deliverEnvelope(policy.messagePartId)
                    val dispatch = checkNotNull(spare.submission())
                    assertTrue(dispatch.html.contains(contentMarker))
                    ReflectionHelpers.callInstanceMethod<Unit>(container, "prepareSwipeTarget",
                        ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType!!, 1))
                    assertTrue(page.holdsSwipeRenderer)
                    assertSame(slot, spare.parent)
                    assertSame("Gesture claim must publish its own policy without another optional read",
                        policy, ReflectionHelpers.getField<Any?>(container, "preparedImagePolicy"))
                    if (!earlyEnvelope) {
                        assertFalse(images().isShown)
                        deliverEnvelope(policy.messagePartId + 1)
                        assertFalse("A stale envelope cannot expose consent", images().isShown)
                        deliverEnvelope(policy.messagePartId)
                    }
                    traverse(320)
                    val pending = images()
                    assertTrue(pending.isShown && pending.height > 0 && pending.width > 0)
                    assertFalse(pending.isClickable || pending.isEnabled || pending.isFocusable)
                    assertFalse(pending.performClick())
                    assertFalse(page.readerLoadStarted)
                    assertFalse(spare.allowsPictures)
                    assertEquals(dispatch, spare.submission())
                    runBlocking { verify(loaderFactory).neighborDocument(eq(reference), eq(317L), eq(generation)) }
                    page.revalidatePendingImagePolicy()
                    assertSame(pending, images())
                    assertFalse(pending.isEnabled)
                    // Only the selected decoded body may replace the inert pending action.
                    top.isSelectedReader = { true }
                    top.resumeReaderPresentation()
                    top.showMessage(account, decodedBody(html = html))
                    traverse(320)
                    val active = images()
                    assertNotSame(pending, active)
                    assertFalse(pending.isAttachedToWindow || pending.isEnabled || pending.isClickable)
                    assertTrue(active.isShown && active.isEnabled && active.isClickable)
                    verify(currentBodyRenderer(), never()).showPictures()
                    return
                }
                if (mode == HeldRowCase.IDLE_CANCEL) {
                    assertTrue(pool.hasReady)
                    assertFalse(spare.parent === slot)
                } else {
                    if (refreshCase) {
                        val navigation = checkNotNull(spare.submission())
                        checkNotNull(refreshSubmitted).invoke(oldRow.copy())
                        assertFalse("Old HTML must be retired even when its indexed row is equal", page.hasSubmittedIdleNext())
                        assertFalse(spare.parent === slot)
                        if (mode != HeldRowCase.LAYOUT_REFRESH) {
                            assertTrue(pool.hasReady)
                            if (mode == HeldRowCase.RESET_DOWN) {
                                val container = page.parentFragment as MessageViewContainerFragment
                                val home = container.activity as app.smallthings.email.legacy.activity.MessageHomeActivity
                                ReflectionHelpers.setField(home, "displayMode", app.smallthings.email.legacy.activity.MessageHomeActivity.DisplayMode.MESSAGE_VIEW)
                                ReflectionHelpers.setField(home, "messageViewContainerFragment", container)
                                val window = mock<android.view.Window>()
                                doReturn(window).whenever(home).window
                                whenever(window.superDispatchTouchEvent(any())).thenReturn(true)
                                org.mockito.kotlin.doCallRealMethod().whenever(home).dispatchTouchEvent(any())
                                org.mockito.kotlin.doCallRealMethod().whenever(home).onUserInteraction()
                                val down = android.view.MotionEvent.obtain(1L, 1L, android.view.MotionEvent.ACTION_DOWN, 5f, 5f, 0)
                                try {
                                    assertTrue(home.dispatchTouchEvent(down))
                                } finally {
                                    down.recycle()
                                }
                                verify(container).interruptIdleNextPreview(keepSubmitted = true)
                            } else {
                                app.smallthings.email.compat.html.cleaner.ReaderHtmlCache.shared.clear()
                            }
                            root.viewTreeObserver.dispatchOnPreDraw()
                            shadowOf(Looper.getMainLooper()).idle()
                            assertNull("Late neutral commit cannot restart retired work", ReflectionHelpers.getField<Any?>(page, "idleNext"))
                            assertTrue(pool.hasReady)
                            assertFalse(spare.parent === slot)
                            assertNull(spare.submission())
                            runBlocking { verify(loaderFactory).neighborDocument(eq(reference), eq(317L), eq(generation)) }
                            return
                        }
                        val replacement = policy.copy(messagePartId = 72L)
                        reply = MessageLoaderHelperFactory.NeighborDocument(
                            html.replace(contentMarker, "fresh-root-body"), 72L, replacement, bodyStamp = storedStamp,
                        )
                        whenever(loaderFactory.currentPressedAccount(replacement)).thenReturn(account)
                        root.measure(View.MeasureSpec.makeMeasureSpec(320, exact), View.MeasureSpec.makeMeasureSpec(480, exact))
                        root.layout(0, 0, 320, 480)
                        root.viewTreeObserver.dispatchOnPreDraw()
                        val next = ReflectionHelpers.getField<Any?>(page, "idleNext")
                        assertNotNull("Installed [A,B] must reoffer B when unread mailbox becomes [B]", next)
                        fun drainNext() {
                            val handler = ReflectionHelpers.getField<android.os.MessageQueue.IdleHandler>(next!!, "queued")
                            android.os.Looper.myQueue().removeIdleHandler(handler)
                            assertFalse(handler.queueIdle())
                        }
                        drainNext()
                        advance(16)
                        shadowOf(Looper.getMainLooper()).idle()
                        if (ReflectionHelpers.getField<Any?>(next!!, "queued") != null) drainNext()
                        assertSame(slot, spare.parent)
                        val refreshed = checkNotNull(spare.submission())
                        assertTrue(refreshed != navigation)
                        assertTrue(refreshed.html.contains("fresh-root-body"))
                        assertFalse(refreshed.html.contains(contentMarker))
                        assertEquals(View.INVISIBLE, spare.visibility)
                        runBlocking { verify(loaderFactory, org.mockito.kotlin.times(2)).neighborDocument(eq(reference), eq(317L), eq(generation)) }
                        checkNotNull(refreshSubmitted).invoke(oldRow.copy(databaseId = 318L))
                        assertFalse(page.hasSubmittedIdleNext())
                        root.viewTreeObserver.dispatchOnPreDraw()
                        assertNull("Replacement database row cannot inherit the old offer", ReflectionHelpers.getField<Any?>(page, "idleNext"))
                        assertTrue(pool.hasReady)
                        return
                    }
                    assertSame(slot, spare.parent)
                    assertEquals(View.INVISIBLE, spare.visibility)
                    assertFalse(spare.allowsPictures)
                    assertTrue(checkNotNull(spare.submission()).html.contains(contentMarker))
                    if (mode == HeldRowCase.FOOTER_HEIGHT) {
                        traverse(320)
                        val visibleBodyHeight = inPage(viewport).bottom - inPage(slot).top
                        assertTrue(visibleBodyHeight > 0 && visibleBodyHeight < root.height - slot.top)
                        assertEquals("Hidden forecast height must end at the mounted footer",
                            visibleBodyHeight, spare.measuredHeight)
                    }
                    if (mode == HeldRowCase.FOOTER_FENCE || mode in setOf(HeldRowCase.IDLE_CLAIM, HeldRowCase.IDLE_DIRECT, HeldRowCase.IDLE_RESIZE, HeldRowCase.FENCE_RESIZE)) {
                        val matchingDrag = mode != HeldRowCase.IDLE_DIRECT
                        assertTrue(page.hasSubmittedIdleNext())
                        whenever(parent.isSwipeTarget(reference)).thenReturn(matchingDrag)
                        val mayReveal: (() -> Boolean)? = if (matchingDrag) ({ true }) else null
                        val initialDispatch = checkNotNull(spare.submission())
                        val frames = if (mode == HeldRowCase.FENCE_RESIZE || mode == HeldRowCase.FOOTER_FENCE) {
                            org.robolectric.shadow.api.Shadow.extract<DelayedViewportFence>(spare).callbacks
                        } else null
                        fun layoutWidth(width: Int) {
                            traverse(width)
                        }
                        if (frames != null) {
                            layoutWidth(320)
                            initialDispatch.finish()
                            checkNotNull(frames.removeFirstOrNull()).invoke()
                        }
                        if (mode == HeldRowCase.IDLE_RESIZE) root.requestLayout()
                        assertTrue(page.claimIdleNextPreview(reference, mayReveal))
                        var retiredFence: (() -> Unit)? = null
                        if (frames != null) {
                            slot.viewTreeObserver.dispatchOnPreDraw()
                            val firstFence = checkNotNull(frames.removeFirstOrNull())
                            if (footer != null) {
                                val previousHeight = footer.height
                                val previousViewport = inPage(viewport)
                                val oldBodyTop = inPage(slot).top
                                footer.layoutParams = footer.layoutParams.apply { height = previousHeight + 48 }
                                traverse(320)
                                assertEquals(previousHeight + 48, footer.height)
                                assertEquals(previousViewport.bottom - 48, inPage(viewport).bottom)
                                assertEquals(oldBodyTop, inPage(slot).top)
                                assertEquals(paneHeight, root.height)
                            } else {
                                layoutWidth(400)
                            }
                            firstFence.invoke()
                            if (footer != null) assertEquals("Changing only the mounted footer invalidates the visual fence",
                                View.INVISIBLE, spare.visibility)
                            assertEquals("A completed resize invalidates the requested fence", View.INVISIBLE, spare.visibility)
                            assertTrue(cover.isShown)
                            slot.viewTreeObserver.dispatchOnPreDraw()
                            val resized = checkNotNull(spare.submission())
                            assertFalse(initialDispatch == resized)
                            layoutWidth(if (footer == null) 400 else 320)
                            slot.viewTreeObserver.dispatchOnPreDraw()
                            resized.finish()
                            checkNotNull(frames.removeFirstOrNull()).invoke()
                            retiredFence = checkNotNull(frames.removeFirstOrNull())
                            layoutWidth(440)
                            retiredFence.invoke()
                            assertEquals("The resized document also needs exact callback-time bounds", View.INVISIBLE, spare.visibility)
                            assertTrue(cover.isShown)
                        }
                        if (mode == HeldRowCase.IDLE_RESIZE) {
                            slot.viewTreeObserver.dispatchOnPreDraw()
                            assertEquals(initialDispatch, spare.submission())
                            root.measure(View.MeasureSpec.makeMeasureSpec(400, exact), View.MeasureSpec.makeMeasureSpec(480, exact))
                            root.layout(0, 0, 400, 480)
                            slot.viewTreeObserver.dispatchOnPreDraw()
                            val resized = checkNotNull(spare.submission())
                            assertFalse("Viewport change must redispatch the bounded local DOM", resized == initialDispatch)
                            assertTrue(resized.html.contains(contentMarker))
                            assertSame(slot, spare.parent)
                            assertFalse(spare.allowsPictures)
                        }
                        assertTrue(page.holdsSwipeRenderer)
                        assertSame(slot, spare.parent)
                        assertFalse(pool.hasReady)
                        assertEquals(View.INVISIBLE, spare.visibility)
                        assertTrue(cover.isShown)
                        assertFalse(page.readerLoadStarted)
                        val folder = mock<app.smallthings.email.legacy.mailstore.LocalFolder>()
                        whenever(folder.databaseId).thenReturn(reference.folderId)
                        whenever(localMessage.folder).thenReturn(folder)
                        whenever(localMessage.uid).thenReturn(reference.uid)
                        whenever(localMessage.accountId).thenReturn(reference.accountId)
                        val expectedDatabaseId = oldRow.databaseId
                        whenever(localMessage.databaseId).thenReturn(expectedDatabaseId)
                        whenever(localMessage.messagePartId).thenReturn(policy.messagePartId)
                        ReflectionHelpers.setField(page, "message", localMessage)
                        top.isSelectedReader = { true }
                        val decoded = decodedBody()
                        fun adopt(): NativeMessageBodyView? = ReflectionHelpers.callInstanceMethod(page, "takeSelectedRenderer",
                            ReflectionHelpers.ClassParameter.from(app.smallthings.email.legacy.mailstore.MessageViewInfo::class.java, decoded),
                            ReflectionHelpers.ClassParameter.from(ReaderBodyPool::class.java, pool),
                            ReflectionHelpers.ClassParameter.from(android.content.Context::class.java, context))
                        val accounts = org.koin.core.context.GlobalContext.get().get<LegacyAccountManager>()
                        if (checkAdoptionContention) {
                            assertOptionalAdoptionDeclinesLockedOrReplacedAccount(accounts, ::adopt)
                            assertSame("A declined adoption leaves the owner's lease available for retirement", slot, spare.parent)
                        }
                        whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(account)
                        assertSame("Exact selection must adopt the submitted spare", spare, adopt())
                        assertNull(spare.parent)
                        retiredFence?.invoke()
                        assertTrue(cover.isShown)
                        assertNull(spare.parent)
                        assertFalse(page.holdsSwipeRenderer)
                        pool.release(spare)
                    }
                }
                return
            }
            if (mode == HeldRowCase.DIRECT_BIND) {
                pool.warm()
                val renderer = checkNotNull(pool.acquireReady(slot.context))
                val body = SwipeDocumentPresentation(pool, renderer, slot)
                try {
                    body.bind(reply.html, readerConfig, (root.height - slot.top).coerceAtLeast(1)) { true }
                    assertSame(slot, renderer.parent)
                    assertTrue(renderer.isAttachedToWindow)
                    assertFalse(renderer.allowsPictures)
                    assertTrue(checkNotNull(renderer.submission()).html.contains(contentMarker))
                } finally {
                    body.release()
                }
                return
            }
            page.refreshLoadingHeader(info(oldRow))
            assertSame(oldRow, ReflectionHelpers.getField<MessageListItem>(page, "pendingRow"))
            val oldWork = kotlinx.coroutines.Job()
            ReflectionHelpers.setField(page, "swipeJob", oldWork)
            val issued = if (mode == HeldRowCase.OLD_GENERATION) generation - 1 else generation
            ReflectionHelpers.setField(page, "swipeRequest", SwipeDocumentRequest(oldRow, issued))
            pool.warm()
            val oldLease = if (mode == HeldRowCase.READING) null else checkNotNull(pool.acquireReady(context))
            if (oldLease != null) {
                slot.addView(oldLease)
                ReflectionHelpers.setField(page, "passiveBody", SwipeDocumentPresentation(pool, oldLease, slot))
            }
            if (mode == HeldRowCase.NEW_GESTURE) {
                // The container retires its prior target before starting the new target's public entry point.
                page.retireSwipeDocument()
                page.refreshLoadingHeader(info(newRow))
                assertTrue(page.prepareSwipeDocument())
            } else {
                page.refreshLoadingHeader(info(newRow))
            }
            assertTrue("The old source loses authority immediately", oldWork.isCancelled)
            if (oldLease != null) {
                assertFalse(slot === oldLease.parent)
                assertTrue(pool.hasReady)
                if (mode == HeldRowCase.REPEATED) {
                    finalRow = row(317L, "Latest")
                    page.refreshLoadingHeader(info(finalRow))
                } else if (mode == HeldRowCase.CANCEL) {
                    whenever(parent.isSwipeTarget(reference)).thenReturn(false)
                    page.retireSwipeDocument()
                }
            }
            page.refreshLoadingHeader(info(finalRow))
            assertSame(finalRow, ReflectionHelpers.getField<MessageListItem>(page, "pendingRow"))
            val expected = when (mode) {
                HeldRowCase.READING, HeldRowCase.DISPLAYED, HeldRowCase.REPEATED,
                HeldRowCase.STALE_POLICY, HeldRowCase.LATE_CANCEL, HeldRowCase.RAW_FRAGMENT, HeldRowCase.NEW_GESTURE -> 1
                else -> 0
            }
            if (mode == HeldRowCase.NEW_GESTURE) {
                val retry = ReflectionHelpers.getField<SwipeDocumentRequest?>(page, "swipeRequest")
                assertNotNull("The held target must restart its own request after the neutral commit", retry)
            }
            val target = reference
            val scheduled = when (mode) {
                HeldRowCase.REPEATED -> 2
                HeldRowCase.CANCEL -> 1
                else -> expected
            }
            verify(parent, times(scheduled)).prioritizeSwipeRenderer(argThat {
                this.reference == target && databaseId == 317L && this.generation == generation
            })
            verify(parent, times(scheduled)).prioritizeSwipeRenderer(any())
            advance(16)
            runBlocking {
                verify(loaderFactory, times(scheduled)).neighborDocument(eq(reference), eq(317L), eq(generation))
                verify(loaderFactory, times(scheduled)).neighborDocument(any(), any(), any())
            }
            // The suspended read cannot reserve a view or publish policy.
            assertTrue(pool.hasReady)
            verify(parent, never()).publishPreparedImagePolicy(any())
            if (mode == HeldRowCase.LATE_CANCEL) {
                whenever(parent.isSwipeTarget(reference)).thenReturn(false)
                page.retireSwipeDocument()
            }
            finishRead.complete(Unit)
            advance(16)
            val checked = expected == 1 && mode != HeldRowCase.LATE_CANCEL
            verify(loaderFactory, if (checked) atLeastOnce() else never()).currentPressedAccount(same(policy))
            val policyAccepted = checked && mode != HeldRowCase.STALE_POLICY
            verify(parent, times(if (policyAccepted) 1 else 0)).publishPreparedImagePolicy(policy)
            val renderers = (0 until slot.childCount).map(slot::getChildAt).filterIsInstance<NativeMessageBodyView>()
            if (policyAccepted) {
                verify(parent, never()).prepareSwipeDocumentFallback(any(), any())
                assertEquals("The accepted source mounts one renderer in the body slot", 1, renderers.size)
                val active = renderers.single()
                assertTrue(active.isAttachedToWindow)
                assertSame(slot, active.parent)
                if (oldLease != null) assertSame(oldLease, active)
                val navigation = checkNotNull(active.submission())
                assertTrue(navigation.html.contains(contentMarker))
                assertFalse(active.allowsPictures)
                assertEquals(View.INVISIBLE, active.visibility)
            } else {
                assertTrue(renderers.isEmpty())
                assertTrue(pool.hasReady)
            }
            assertFalse(page.readerLoadStarted)
        } finally {
            page.retireSwipeDocument()
            finishRead.cancel()
            ReflectionHelpers.callInstanceMethod<Unit>(page, "retirePendingEnvelope")
            pool.close()
        }
    }

    @Test
    fun pendingHeaderOnlyDispatchesTextChangesForChangedLabels() = exercise {
        whenever(top.messageHeaderView.visibility).thenReturn(View.GONE)
        fun bind(subject: String?, sender: String) {
            val row = mock<MessageListItem>()
            whenever(row.messageReference).thenReturn(reference)
            whenever(row.account).thenReturn(account)
            whenever(row.uniqueId).thenReturn(12L)
            whenever(row.threadCount).thenReturn(1)
            whenever(row.subject).thenReturn(subject)
            whenever(row.displayName).thenReturn(sender)
            whenever(row.previewText).thenReturn("Preview for $sender")
            reader.refreshLoadingHeader(MessageListInfo(listOf(row), false, false, false, false))
        }
        bind(null, "Alice")
        val shell = top.findViewById<View>(R.id.header_container)
        val cover = top.findViewById<TextView>(R.id.reader_pending_body_cover)
        assertTrue(cover.text.isNullOrEmpty())
        assertEquals(View.VISIBLE, cover.visibility)
        assertFalse(shell.findViewById<View>(R.id.menu_overflow).isClickable)
        assertFalse(shell.findViewById<View>(R.id.flagged).isClickable)
        val subject = shell.findViewById<TextView>(R.id.subject)
        val sender = shell.findViewById<TextView>(R.id.from)
        assertEquals(host.getString(R.string.general_no_subject), subject.text.toString())
        var subjectWrites = 0
        var senderWrites = 0
        subject.doAfterTextChanged { subjectWrites++ }
        sender.doAfterTextChanged { senderWrites++ }

        bind("", "Alice")
        assertEquals(0, subjectWrites)
        assertEquals(0, senderWrites)
        bind("Updated", "Alice")
        assertEquals("Updated", subject.text.toString())
        assertEquals(1, subjectWrites)
        assertEquals(0, senderWrites)
        bind("Updated", "")
        assertEquals(View.GONE, sender.visibility)
        assertEquals(1, senderWrites)
        reader.refreshLoadingHeader(null)
        assertEquals(View.GONE, shell.visibility)
        assertEquals(View.VISIBLE, cover.visibility)
        assertTrue(cover.text.isNullOrEmpty())
        bind("Updated", "Ben")
        assertEquals(View.VISIBLE, shell.visibility)
        assertEquals(View.VISIBLE, sender.visibility)
        assertEquals("Ben", sender.text.toString())
        assertEquals(1, subjectWrites)
        assertEquals(2, senderWrites)
    }

    @Test
    fun pendingCoverNeverDisplaysIndexedBodyAtDifferentReaderZooms() = exercise {
        val sizes = app.smallthings.email.legacy.LegacyMail.fontSizes
        val saved = sizes.messageViewContentAsPercent
        val cover = top.findViewById<TextView>(R.id.reader_pending_body_cover)
        val lineHeight = cover.lineHeight
        try {
            for (zoom in listOf(100, 175, 85)) {
                sizes.messageViewContentAsPercent = zoom
                val row = mock<MessageListItem>()
                whenever(row.messageReference).thenReturn(reference)
                whenever(row.account).thenReturn(account)
                whenever(row.uniqueId).thenReturn(12L)
                whenever(row.threadCount).thenReturn(1)
                whenever(row.displayName).thenReturn("Fixture sender")
                whenever(row.subject).thenReturn("Fixture subject")
                whenever(row.previewText).thenReturn("Indexed text must stay in the list")
                reader.refreshLoadingHeader(MessageListInfo(listOf(row), false, false, false, false))
                verify(row, never()).previewText
                assertEquals(View.VISIBLE, cover.visibility)
                assertTrue(cover.text.isNullOrEmpty())
                assertEquals(lineHeight, cover.lineHeight)
            }
            reader.refreshLoadingHeader(null)
            assertEquals(View.VISIBLE, cover.visibility)
            assertTrue(cover.text.isNullOrEmpty())
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, cover.importantForAccessibility)
        } finally {
            sizes.messageViewContentAsPercent = saved
        }
    }

    @Test
    fun pendingRowBindsKnownAccountBadgeAndCryptoWithoutALocalEnvelope() = exercise {
        ReflectionHelpers.setField(reader, "showAccountIndicator", true)
        val configured = account.copy(openPgpProvider = "app.fixture.crypto")
        val row = mock<MessageListItem>()
        whenever(row.messageReference).thenReturn(reference)
        whenever(row.account).thenReturn(configured)
        whenever(row.uniqueId).thenReturn(12L)
        whenever(row.threadCount).thenReturn(1)
        whenever(row.subject).thenReturn("Pending subject")
        whenever(row.displayName).thenReturn("Pending sender")
        whenever(row.previewText).thenReturn("Pending body")

        reader.refreshLoadingHeader(MessageListInfo(listOf(row), false, false, false, false))
        val badge = top.findViewById<NativeReaderAccountBadge>(R.id.account_name)
        assertEquals(configured.profile.name, badge.text.toString())
        assertEquals(View.VISIBLE, badge.visibility)
        assertEquals(View.VISIBLE, top.findViewById<View>(R.id.crypto_status_icon).visibility)
    }

    @Test
    fun preparedRemoteConsentUsesTheSameBodyOriginAndBecomesActiveOnlyOnSelection() = exercise {
        assertPreparedRemoteConsentGeometry()
    }

    @Test
    fun contactBasedRemoteConsentSharesTheBodyOriginWithoutAPendingContactLookup() {
        val selectedLookup = CountDownLatch(1)
        val contacts = mock<ContactRepository>()
        whenever(contacts.hasContactFor(any())).thenAnswer {
            selectedLookup.countDown()
            false
        }
        exercise(contactRepository = contacts, showPictures = ShowPictures.ONLY_FROM_CONTACTS) {
            whenever(localMessage.from).thenReturn(arrayOf(Address("sender@example.invalid", "Synthetic sender")))
            assertPreparedRemoteConsentGeometry {
                advance(500)
                verifyNoInteractions(contacts)
                verify(webView, never()).showPictures()
            }

            advance(16)
            assertTrue(selectedLookup.await(5, TimeUnit.SECONDS))
            advance(16)
            verify(contacts).hasContactFor(any())
            verify(webView, never()).showPictures()
            assertTrue(top.findViewById<View>(R.id.show_pictures).isShown)
        }
    }

    @Test
    fun publishedReplacementAfterWorkerCompletesRejectsCompactActionBeforeMainDelivery() = exercise {
        val accounts = org.koin.core.context.GlobalContext.get().get<LegacyAccountManager>()
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        top.setCompactActions(true)
        top.resumeReaderPresentation()
        callbacks.onMessageViewInfoLoadFinished(decodedBody(html = "<img src='https://fixture.invalid/snapshot.png'>"))
        val image = top.findViewById<NativeXmlButton>(R.id.reader_footer_images)
        assertTrue(image.isEnabled)
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val runWorker = CountDownLatch(1)
        val workerFinished = CountDownLatch(1)
        val dispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                executor.execute {
                    try {
                        check(runWorker.await(5, TimeUnit.SECONDS))
                        block.run()
                    } finally {
                        workerFinished.countDown()
                    }
                }
            }
        }
        ReflectionHelpers.setField(top, "footerAccountDispatcher", dispatcher)
        whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(account)
        try {
            image.performClick()
            advance(0)
            runWorker.countDown()
            assertTrue(workerFinished.await(5, TimeUnit.SECONDS))
            // The authoritative IO block has completed. Its main-thread continuation is still queued.
            whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(account.copy(
                email = "replacement@example.invalid",
            ))
            advance(1)
            verify(currentBodyRenderer(), never()).showPictures()
            val pending = ReflectionHelpers.getField<Map<Any, kotlinx.coroutines.Job>>(top, "footerCommands")
            assertTrue(pending.isEmpty())
        } finally {
            runWorker.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun contendedMainPublicationRechecksAuthoritativelyAndDeliversOneCompactAction() = exercise {
        val accounts = org.koin.core.context.GlobalContext.get().get<LegacyAccountManager>()
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        top.setCompactActions(true)
        top.resumeReaderPresentation()
        callbacks.onMessageViewInfoLoadFinished(decodedBody(html = "<img src='https://fixture.invalid/retry.png'>"))
        val flushAccount = queueFooterAccountLookup()
        whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(null, account)
        val readCount = AtomicInteger()
        whenever(accounts.findById(account.id)).thenAnswer { readCount.incrementAndGet(); account }
        top.findViewById<NativeXmlButton>(R.id.reader_footer_images).performClick()
        flushAccount()
        assertEquals(1, readCount.get())
        verify(currentBodyRenderer(), never()).showPictures()
        advance(32)
        flushAccount()
        assertEquals(2, readCount.get())
        verify(currentBodyRenderer()).showPictures()
    }

    @Test
    fun compactTapWaitsForAuthoritativeAccountWithoutBlockingMainOrRequiringAnotherTap() = exercise {
        assertContendedFooterLookup(retire = false)
    }

    @Test
    fun compactTapCannotOutliveSelectionEvenIfAuthoritativeLookupEventuallySucceeds() = exercise {
        assertContendedFooterLookup(retire = true)
    }

    private fun Session.assertContendedFooterLookup(retire: Boolean) {
        val accounts = org.koin.core.context.GlobalContext.get().get<LegacyAccountManager>()
        whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(account)
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        // The test Host has no fullscreen toolbar. Apply compact placement after its real header callback.
        top.setCompactActions(true)
        top.resumeReaderPresentation()
        callbacks.onMessageViewInfoLoadFinished(decodedBody(html = "<img src='https://fixture.invalid/contended.png'>"))
        val image = top.findViewById<NativeXmlButton>(R.id.reader_footer_images)
        assertTrue(image.isEnabled)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val thread = AtomicReference<Thread>()
        whenever(accounts.findById(account.id)).thenAnswer {
            thread.set(Thread.currentThread())
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            account
        }
        try {
            image.performClick()
            assertTrue("Account lookup must run on a worker", entered.await(5, TimeUnit.SECONDS))
            assertFalse(Looper.getMainLooper().thread === thread.get())
            val jobs = ReflectionHelpers.getField<Map<Any, kotlinx.coroutines.Job>>(top, "footerCommands")
            val command = jobs.values.single()
            image.performClick()
            assertEquals(1, jobs.size)
            verify(currentBodyRenderer(), never()).showPictures()
            if (retire) {
                top.pauseSelectedFrame()
                top.resumeReaderPresentation()
                assertFalse(image.isAttachedToWindow)
            }
            release.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!command.isCompleted && System.nanoTime() < deadline) {
                advance(1)
                Thread.yield()
            }
            assertTrue("Validated action must terminate", command.isCompleted)
            verify(currentBodyRenderer(), times(if (retire) 0 else 1)).showPictures()
        } finally {
            release.countDown()
        }
    }

    private fun Session.queueFooterAccountLookup(): () -> Unit {
        val accounts = org.koin.core.context.GlobalContext.get().get<LegacyAccountManager>()
        whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(account)
        val dispatcher = StandardTestDispatcher()
        ReflectionHelpers.setField(top, "footerAccountDispatcher", dispatcher)
        return {
            advance(0)
            dispatcher.scheduler.runCurrent()
            advance(0)
        }
    }

    @Test
    fun compactReplacementPublishesOnePhysicalStripAndRevokesOldBodyDuringRemoval() = exercise {
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        // The test Host has no fullscreen toolbar. Apply compact placement after its real header callback.
        top.setCompactActions(true)
        top.resumeReaderPresentation()
        callbacks.onMessageViewInfoLoadFinished(decodedBody(html = "<img src='https://fixture.invalid/old.png'>"))
        val old = top.findViewById<NativeXmlButton>(R.id.reader_footer_images)
        assertTrue(old.isEnabled)
        val previous = currentBodyRenderer()
        val container = top.findViewById<ViewGroup>(R.id.message_container)
        var removedBody = false
        container.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View, child: View) = Unit
            override fun onChildViewRemoved(parent: View, child: View) {
                removedBody = true
                old.performClick()
            }
        })
        val installed = mutableListOf<View>()
        top.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewRemoved(parent: View, child: View) = Unit
            override fun onChildViewAdded(parent: View, child: View) {
                if (child.findViewById<View>(R.id.reader_footer_images) != null) installed.add(child)
            }
        })
        try {
            callbacks.onMessageViewInfoLoadFinished(decodedBody(html = "<img src='https://fixture.invalid/current.png'>"))
            assertTrue(removedBody)
            assertEquals("Only the final decoded binding may install buttons", 1, installed.size)
            assertFalse(old.isAttachedToWindow)
            assertTrue(installed.single().findViewById<NativeXmlButton>(R.id.reader_footer_images).isEnabled)
            verify(previous, never()).showPictures()
            verify(currentBodyRenderer(), never()).showPictures()
        } finally {
            top.setOnHierarchyChangeListener(null)
            container.setOnHierarchyChangeListener(null)
        }
    }

    @Test
    fun compactFooterActionsMatchTheInflatedWindowRecipe() = exercise {
        for (theme in listOf(ThemeR.style.Theme2_Main_Light, ThemeR.style.Theme2_Main_Dark)) {
            for (scale in listOf(1f, 2f)) {
                val config = Configuration(host.resources.configuration).apply { fontScale = scale }
                val window = ContextThemeWrapper(host.createConfigurationContext(config), theme)
                val strip = ReaderActionStrip(window, owner = null, blocked = false, canReply = false) {}
                val expected = LayoutInflater.from(window).inflate(R.layout.reader_footer_action, null) as NativeXmlButton
                try {
                    expected.setText(R.string.reply_action)
                    expected.label.setTextLayout(maxLines = Int.MAX_VALUE)
                    expected.joinActionSurface()
                    expected.isEnabled = false
                    val actual = strip.reply
                    assertEquals(expected.label.getText(), actual.label.getText())
                    assertEquals(expected.minimumTouchTargetDp, actual.minimumTouchTargetDp)
                    assertEquals(expected.preferredWidth(compact = false), actual.preferredWidth(compact = false))
                    for (width in listOf(72, 180)) {
                        assertEquals(expected.intrinsicHeight(width), actual.intrinsicHeight(width))
                    }
                    for (field in listOf("palette", "focusOutlinePalette", "focusedLabelPalette")) {
                        assertEquals(field, ReflectionHelpers.getField<Any?>(expected, field),
                            ReflectionHelpers.getField<Any?>(actual, field))
                    }
                } finally {
                    strip.retire()
                    expected.close()
                }
            }
        }
    }

    @Test
    fun headerAndFooterImageActionsMeasureOneLeadingIcon() = exercise {
        val header = LayoutInflater.from(host).inflate(R.layout.reader_show_pictures, null)
        val strip = ReaderActionStrip(host, owner = null, blocked = true, canReply = false) {}
        try {
            for (action in listOf(header.findViewById<NativeXmlButton>(R.id.show_pictures), strip.images)) {
                val label = host.getString(R.string.message_view_show_remote_images_action)
                assertEquals(label, action.text.toString())
                val withIcon = action.preferredWidth(compact = false)
                action.setLeadingIcon(null)
                assertTrue("Image action must reserve native leading icon space", withIcon > action.preferredWidth(compact = false))
            }
        } finally {
            strip.retire()
        }
    }

    @Test
    fun trustedProjectedContactRetiresTheActionAfterSelection() = exercise(
        showPictures = ShowPictures.ONLY_FROM_CONTACTS,
        contactRepository = mock<ContactRepository>().apply { whenever(hasContactFor(any())).thenReturn(true) },
    ) {
        // Keep the selected-only contact result pending until the blocked reader has been measured.
        val lookupDispatcher = StandardTestDispatcher()
        ReflectionHelpers.setField(top, "contactImageGate", ReaderContactImageGate(lookupDispatcher))
        whenever(localMessage.from).thenReturn(arrayOf(Address("sender@example.invalid", "Synthetic sender")))
        top.setShowAccountIndicator(true)
        val header = top.findViewById<MessageHeader>(R.id.header_container)
        populateConsentFixtureHeader(header)
        header.bindAccountIndicator(account, true)
        val badge = header.findViewById<NativeReaderAccountBadge>(R.id.account_name)
        val consentGeometry = mutableListOf<String>()
        val consentPixels = mutableMapOf<String, IntArray>()
        fun capture(state: String) {
            val footer = header.findViewById<ReaderHeaderFooter>(R.id.reader_header_footer)
            val body = top.findViewById<View>(R.id.reader_body_slot)
            val action = top.findViewById<NativeXmlButton>(R.id.show_pictures)
            consentGeometry += listOf(state, header.height, body.top, footer.height,
                badge.left, badge.top, badge.width, badge.height, action.width, action.height,
                action.isShown, action.isEnabled, action.isClickable, action.isFocusable).joinToString("\t")
            if (action.isShown) consentPixels[state] = pixelsWithin(top, action)
            recordCompactHeader(top, "trusted-consent-$state", "320")
        }

        assertPreparedRemoteConsentGeometry(captureState = ::capture)
        val projectedInk = checkNotNull(consentPixels["projected"])
        val selectedInk = checkNotNull(consentPixels["selected-blocked"])
        assertEquals(projectedInk.size, selectedInk.size)
        assertTrue("Pending and active consent use distinct shared ink", !projectedInk.contentEquals(selectedInk))
        val action = top.findViewById<NativeXmlButton>(R.id.show_pictures)
        val row = top.findViewById<View>(R.id.extra_header_container)
        val body = top.findViewById<View>(R.id.reader_body_slot)
        val blockedTop = body.top
        val blockedRowHeight = row.height
        assertTrue(action.isShown && action.isEnabled && action.isClickable && action.isFocusable && badge.isShown)
        assertEquals(host.getString(R.string.message_view_show_remote_images_action), action.text.toString())
        verify(webView, never()).showPictures()

        lookupDispatcher.scheduler.runCurrent()
        // The cache planner finishes on IO and reports the resolved image state on the main thread.
        val deadline = System.nanoTime() + 5_000_000_000L
        do {
            advance(16)
            if (!content.hasHiddenExternalImages) break
            Thread.sleep(1)
        } while (System.nanoTime() < deadline)
        assertFalse("Approved image plan must report its final state", content.hasHiddenExternalImages)
        top.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        top.layout(0, 0, 320, 480)

        verify(currentBodyRenderer()).showPictures()
        assertTrue(badge.isShown)
        assertFalse(action.isShown)
        assertFalse(action.mergedRowAccessibility.isNodePresent())
        assertEquals("Resolved contact consent must preserve the inline slot (previous height=$blockedRowHeight)",
            View.INVISIBLE, row.visibility)
        assertTrue(blockedRowHeight >= 48)
        capture("resolved")
        System.getProperty("emailGraphicsEvidenceDir")?.let { evidenceDirectory ->
            val destination = Paths.get(evidenceDirectory).toRealPath().resolve("reader-trusted-consent-320.tsv")
            val columns = listOf("state", "header_height", "body_top", "footer_height",
                "badge_left", "badge_top", "badge_width", "badge_height", "action_width", "action_height",
                "action_shown", "action_enabled", "action_clickable", "action_focusable")
            Files.writeString(destination, columns.joinToString("\t") + "\n" +
                consentGeometry.joinToString("\n", postfix = "\n"), StandardOpenOption.CREATE_NEW)
        }
        assertEquals("Trusted contact preserves the prepared body origin; consent height=$blockedRowHeight",
            blockedTop, body.top)
    }

    @Test
    fun trustedNoBadgeUsesOverflowWithoutChangingBodyOrigin() = exercise(
        showPictures = ShowPictures.ONLY_FROM_CONTACTS,
        contactRepository = mock<ContactRepository>().apply { whenever(hasContactFor(any())).thenReturn(true) },
    ) {
        val lookupDispatcher = StandardTestDispatcher()
        ReflectionHelpers.setField(top, "contactImageGate", ReaderContactImageGate(lookupDispatcher))
        whenever(localMessage.from).thenReturn(arrayOf(Address("sender@example.invalid", "Synthetic sender")))
        val header = top.findViewById<MessageHeader>(R.id.header_container)
        val slot = top.findViewById<View>(R.id.reader_body_slot)
        header.visibility = View.VISIBLE
        fun bodyTop(): Int {
            top.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            top.layout(0, 0, 320, 480)
            return slot.top
        }
        val initially = bodyTop()
        top.isSelectedReader = { false }
        top.presentPendingImageConsent(true, ShowPictures.ONLY_FROM_CONTACTS)
        assertEquals(initially, bodyTop())
        assertNull(top.imageConsentMenuOwner())
        assertFalse(top.findViewById<View>(R.id.show_pictures).isShown)

        top.isSelectedReader = { true }
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        callbacks.onMessageViewInfoLoadFinished(decodedBody(html = "<img src='https://fixture.invalid/image.png'>"))
        val blocked = bodyTop()
        val owner = checkNotNull(top.imageConsentMenuOwner())
        assertNull(header.findViewById<View>(R.id.account_name))
        assertFalse(top.findViewById<NativeXmlButton>(R.id.show_pictures).mergedRowAccessibility.isNodePresent())
        verify(currentBodyRenderer(), never()).showPictures()

        lookupDispatcher.scheduler.runCurrent()
        advance(16)
        assertEquals(blocked, bodyTop())
        assertNull(top.imageConsentMenuOwner())
        assertFalse(top.consentToImagesFromMenu(owner))
        verify(currentBodyRenderer()).showPictures()
    }

    @Test
    fun pendingNeighborDoesNotInvalidateSelectedOverflowConsent() = exercise {
        val neighbor = LayoutInflater.from(host).inflate(R.layout.message, null) as MessageTopView
        neighbor.messageHeaderView.visibility = View.VISIBLE
        val pages = FrameLayout(host)
        (top.parent as ViewGroup).removeView(top)
        pages.addView(top)
        pages.addView(neighbor)
        host.setContentView(pages)
        top.isSelectedReader = { true }
        val header = top.findViewById<MessageHeader>(R.id.header_container)
        // The session uses a mock header for data callbacks. Measure the actual selected footer.
        header.visibility = View.VISIBLE

        val actionId = R.id.show_remote_images_from_menu
        lateinit var selectedMenu: Menu
        var invalidations = 0
        fun invalidateSharedMenu() {
            invalidations++
            selectedMenu = PopupMenu(host, top).apply { inflate(R.menu.message_view_option_menu) }.menu
            val item = checkNotNull(selectedMenu.findItem(actionId))
            ReflectionHelpers.callInstanceMethod<Unit>(reader, "prepareImageConsentMenu",
                ReflectionHelpers.ClassParameter.from(MenuItem::class.java, item))
        }
        top.onImageConsentMenuChanged = ::invalidateSharedMenu
        neighbor.onImageConsentMenuChanged = ::invalidateSharedMenu
        fun measure(page: MessageTopView) {
            page.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            page.layout(0, 0, 320, 480)
        }

        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        top.presentPendingBody()
        val html = "<img src='https://fixture.invalid/selected.png'>"
        callbacks.onMessageViewInfoLoadFinished(decodedBody(html = html))
        measure(top)
        val cover = top.findViewById<View>(R.id.reader_pending_body_cover)
        val completion = captureCompletion(currentBodyRenderer(), html)
        assertTrue(cover.isShown)
        completion.onFinished(null)
        assertEquals(View.GONE, cover.visibility)
        advance(16)
        assertTrue("The visible selected footer must route consent to overflow",
            top.findViewById<ReaderHeaderFooter>(R.id.reader_header_footer).isConsentInOverflow)
        val owner = checkNotNull(top.imageConsentMenuOwner())
        val selectedAction = checkNotNull(selectedMenu.findItem(actionId))
        assertTrue(selectedAction.isVisible && selectedAction.isEnabled)
        assertEquals(host.getString(R.string.message_view_show_remote_images_action), selectedAction.title.toString())
        val initialInvalidations = invalidations

        neighbor.presentPendingImageConsent(true, ShowPictures.NEVER)
        measure(neighbor)
        val pendingFooter = neighbor.findViewById<ReaderHeaderFooter>(R.id.reader_header_footer)
        val pendingAction = neighbor.findViewById<NativeXmlButton>(R.id.show_pictures)
        assertTrue(pendingFooter.isConsentInOverflow)
        assertFalse(pendingAction.isShown || pendingAction.isEnabled || pendingAction.isClickable)
        assertFalse(pendingAction.mergedRowAccessibility.isNodePresent())
        assertNull(neighbor.imageConsentMenuOwner())
        assertFalse(neighbor.consentToImagesFromMenu(owner))
        advance(16)
        assertEquals("Pending overflow placement invalidated the selected menu", initialInvalidations, invalidations)
        assertSame(selectedAction, selectedMenu.findItem(actionId))
        assertSame(owner, top.imageConsentMenuOwner())
        verify(currentBodyRenderer(), never()).showPictures()

        neighbor.retirePendingImageConsent()
        measure(neighbor)
        assertFalse(pendingFooter.isConsentInOverflow)
        advance(16)
        assertEquals("Pending overflow retirement invalidated the selected menu", initialInvalidations, invalidations)

        header.bindAccountIndicator(account, true)
        measure(top)
        advance(16)
        assertTrue(top.findViewById<ReaderHeaderFooter>(R.id.reader_header_footer).isConsentInline)
        assertTrue(invalidations > initialInvalidations)
        assertFalse(selectedMenu.findItem(actionId).isVisible)
        assertNull(top.imageConsentMenuOwner())

        val inlineInvalidations = invalidations
        header.bindAccountIndicator(account, false)
        measure(top)
        advance(16)
        assertTrue(invalidations > inlineInvalidations)
        assertTrue(selectedMenu.findItem(actionId).isVisible)
        assertSame(owner, top.imageConsentMenuOwner())
        assertTrue(selectedMenu.performIdentifierAction(actionId, 0))
        advance(16)
        assertFalse(selectedMenu.findItem(actionId).isVisible)
        assertNull(top.imageConsentMenuOwner())
        verify(currentBodyRenderer()).showPictures()
    }

    @Test
    fun contactOverflowConsentRetainsTheIssuingBodyAcrossMenuAndPolicyChanges() =
        assertOverflowImageConsentAuthority(ShowPictures.ONLY_FROM_CONTACTS)

    @Test
    fun neverOverflowConsentRetainsTheIssuingBodyAcrossMenuAndSelectionChanges() =
        assertOverflowImageConsentAuthority(ShowPictures.NEVER)

    private fun assertOverflowImageConsentAuthority(policy: ShowPictures) = exercise(showPictures = policy) {
        // No sender means there is no contact lookup. The test owns manual activation exclusively.
        top.isSelectedReader = { true }
        val header = top.findViewById<MessageHeader>(R.id.header_container)
        header.visibility = View.VISIBLE
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        callbacks.onMessageViewInfoLoadFinished(decodedBody(html = "<img src='https://fixture.invalid/first.png'>"))

        fun prepare(item: MenuItem) {
            ReflectionHelpers.callInstanceMethod<Unit>(reader, "prepareImageConsentMenu",
                ReflectionHelpers.ClassParameter.from(MenuItem::class.java, item))
        }
        fun menu(): Menu = PopupMenu(host, top).apply { inflate(R.menu.message_view_option_menu) }.menu
        val id = R.id.show_remote_images_from_menu
        fun measure() {
            top.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            top.layout(0, 0, 320, 480)
        }
        measure()
        assertNull(header.findViewById<View>(R.id.account_name))
        assertFalse(header.findViewById<NativeXmlButton>(R.id.show_pictures).mergedRowAccessibility.isNodePresent())
        assertNotNull(top.imageConsentMenuOwner())
        val oldMenu = menu()
        val old = checkNotNull(oldMenu.findItem(id))
        prepare(old)
        assertTrue(old.isVisible)
        assertEquals(host.getString(R.string.message_view_show_remote_images_action), old.title.toString())
        top.isSelectedReader = { false }
        oldMenu.performIdentifierAction(id, 0)
        verify(currentBodyRenderer(), never()).showPictures()
        top.isSelectedReader = { true }

        // NEVER continues to allow a deliberate per-message manual opt-in for the already blocked body.
        val accounts = org.koin.core.context.GlobalContext.get().get<LegacyAccountManager>()
        whenever(accounts.findById(account.id)).thenReturn(account.copy(showPictures = ShowPictures.NEVER))
        prepare(old)
        assertTrue(old.isVisible)

        callbacks.onMessageViewInfoLoadFinished(decodedBody(html = "<img src='https://fixture.invalid/replacement.png'>"))
        measure()
        val replacementMenu = menu()
        val replacement = checkNotNull(replacementMenu.findItem(id))
        prepare(replacement)
        prepare(old)
        assertFalse(old.isVisible)
        oldMenu.performIdentifierAction(id, 0)
        verify(currentBodyRenderer(), never()).showPictures()
        assertTrue(replacement.isVisible)
        assertTrue(replacementMenu.performIdentifierAction(id, 0))
        verify(currentBodyRenderer()).showPictures()
        assertNull(top.imageConsentMenuOwner())
    }

    @Test
    fun consentSharesTheAccountRowAboveAttachmentsAndUsesOverflowWhenBoundsPreventInlineFit() = exercise {
        val header = LayoutInflater.from(host).inflate(R.layout.message_view_header, null) as MessageHeader
        header.bindAccountIndicator(UiFakeLegacyAccount.create(name = "Receiving account"), true)
        val footer = header.findViewById<ReaderHeaderFooter>(R.id.reader_header_footer)
        val row = header.findViewById<ViewStub>(R.id.reader_show_pictures_stub).inflate()
        val width = View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY)
        val wrapHeight = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        fun assertFallback(widthSpec: Int, heightSpec: Int) {
            footer.placeConsent(View.VISIBLE)
            footer.measure(widthSpec, heightSpec)
            assertTrue(footer.isConsentInOverflow)
            assertFalse(footer.isConsentInline)
            assertEquals(View.GONE, row.visibility)
            val blockedHeight = footer.measuredHeight
            footer.placeConsent(View.GONE)
            footer.measure(widthSpec, heightSpec)
            assertEquals("Overflow must leave no extra footer height", blockedHeight, footer.measuredHeight)
        }

        footer.placeConsent(View.VISIBLE)
        footer.measure(width, wrapHeight)
        assertTrue(footer.isConsentInline)
        val accountAndActionHeight = footer.measuredHeight
        header.setAttachmentSummary("1 attachment", "View")
        footer.measure(width, wrapHeight)
        footer.layout(0, 0, 320, footer.measuredHeight)
        val attachment = header.findViewById<View>(R.id.attachment_summary_container)
        assertTrue(footer.isConsentInline && !footer.isConsentInOverflow)
        assertEquals(View.VISIBLE, attachment.visibility)
        assertEquals(accountAndActionHeight, attachment.top)
        assertTrue(row.bottom <= attachment.top)
        assertEquals(attachment.bottom, footer.measuredHeight)
        assertFallback(width, View.MeasureSpec.makeMeasureSpec(accountAndActionHeight, View.MeasureSpec.AT_MOST))

        header.hideAttachmentSummary()
        assertFallback(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.AT_MOST), wrapHeight)
        assertFallback(width, View.MeasureSpec.makeMeasureSpec(40, View.MeasureSpec.AT_MOST))
        footer.placeConsent(View.VISIBLE)
        footer.measure(width, wrapHeight)
        assertTrue(footer.isConsentInline)
        assertFalse(footer.isConsentInOverflow)
        assertEquals(View.VISIBLE, row.visibility)
    }

    @Test
    fun pendingPolicyDeclinesBusyAccountWithoutBlocking() = exercise { checkAdvisoryAccount(AdvisoryAccount.BUSY) }

    @Test
    fun pendingPolicyAcceptsCurrentAccountWithoutBlocking() = exercise { checkAdvisoryAccount(AdvisoryAccount.ORIGINAL) }

    @Test
    fun pendingPolicyRejectsSameIdReplacementWithoutBlocking() = exercise { checkAdvisoryAccount(AdvisoryAccount.REPLACED) }

    @Test
    fun pendingPolicyRejectsEqualCopyFromAnotherPublication() = exercise { checkAdvisoryAccount(AdvisoryAccount.EQUAL_COPY) }

    private enum class AdvisoryAccount { BUSY, ORIGINAL, REPLACED, EQUAL_COPY }

    private fun Session.checkAdvisoryAccount(state: AdvisoryAccount) {
        val owner = account.copy(isFinishedSetup = true)
        val loaded = when (state) {
            AdvisoryAccount.BUSY -> null
            AdvisoryAccount.ORIGINAL -> owner
            AdvisoryAccount.REPLACED -> owner.copy(name = "Replacement with the same account ID")
            AdvisoryAccount.EQUAL_COPY -> owner.copy().also { replacement ->
                assertEquals(owner, replacement)
                assertFalse(owner === replacement)
            }
        }
        val accounts = org.koin.core.context.GlobalContext.get().get<LegacyAccountManager>()
        var blockingReads = 0
        var cacheReads = 0
        whenever(accounts.findById(owner.id)).thenAnswer { blockingReads++; loaded ?: owner }
        whenever(accounts.tryGetLoadedAccount(owner.id)).thenAnswer { cacheReads++; loaded }
        val html = HtmlSettings(useDarkMode = false, useFixedWidthFont = false)
        val settings = mock<app.smallthings.email.feature.mail.message.reader.api.html.MessageReaderHtmlSettingsProvider>()
        whenever(settings.create()).thenReturn(html)
        val factory = MessageLoaderHelperFactory(mock(), settings, mock(), accounts, mock())
        val policy = PreparedReaderImagePolicy(
            reference, 317L, 71L, app.smallthings.email.compat.html.cleaner.ReaderHtmlCache.shared.currentGeneration(),
            html, owner.showPictures, true,
        )
        whenever(loaderFactory.isCurrentReaderImagePolicy(policy)).thenAnswer { factory.isCurrentReaderImagePolicy(policy) }
        whenever(loaderFactory.currentPressedAccount(policy)).thenAnswer { factory.currentPressedAccount(policy) }

        val parent = mock<MessageViewContainerFragment>()
        whenever(parent.isActive).thenReturn(true)
        val page = spy(reader)
        doReturn(top).whenever(page).view
        doReturn(host).whenever(page).viewLifecycleOwner
        doReturn(parent).whenever(page).parentFragment
        val row = mock<MessageListItem>()
        whenever(row.messageReference).thenReturn(reference)
        whenever(row.databaseId).thenReturn(policy.databaseId)
        whenever(row.account).thenReturn(owner)
        ReflectionHelpers.setField(page, "pendingRow", row)
        ReflectionHelpers.setField(page, "pendingEnvelopePartId", policy.messagePartId)
        top.isSelectedReader = { false }
        page.bindPendingImagePolicy(policy)
        assertEquals("Advisory policy must not enter the blocking account store", 0, blockingReads)
        assertEquals(1, cacheReads)
        val bound = ReflectionHelpers.getField<PreparedReaderImagePolicy?>(page, "pendingImagePolicy")
        if (state == AdvisoryAccount.ORIGINAL) {
            assertSame(policy, bound)
            val action = top.findViewById<View>(R.id.show_pictures)
            assertFalse(action.isEnabled || action.isClickable)
        } else {
            assertNull(bound)
        }
        assertFalse(top.hasDisplayedMessageBody())
        verify(webView, never()).showPictures()
    }

    @Test
    fun stagedConsentRetiresWhenItsPolicyIsInvalidBeforeAnotherSwipe() = exercise {
        val policy = PreparedReaderImagePolicy(
            reference, 2, 3, 1, HtmlSettings(useDarkMode = false, useFixedWidthFont = false),
            ShowPictures.ONLY_FROM_CONTACTS, true,
        )
        val realHeader = top.findViewById<MessageHeader>(R.id.header_container)
        realHeader.visibility = View.VISIBLE
        realHeader.bindAccountIndicator(account, true)
        top.presentPendingImageConsent(policy.hasExternalImages, policy.showPictures)
        val pending = top.findViewById<View>(R.id.show_pictures)
        top.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        top.layout(0, 0, 320, 480)
        assertTrue(pending.isShown)
        ReflectionHelpers.setField(reader, "pendingImagePolicy", policy)
        // The host factory rejects the stale advisory snapshot. The swipe admission path uses the same check.
        reader.revalidatePendingImagePolicy()
        assertFalse(pending.isShown)
    }

    @Test
    fun containerDeclinesBusyPreparedPolicyBeforePublishingToThePager() = exercise {
        val accounts = org.koin.core.context.GlobalContext.get().get<LegacyAccountManager>()
        val factory = MessageLoaderHelperFactory(mock(), mock(), mock(), accounts, mock())
        val policy = PreparedReaderImagePolicy(
            reference, 317L, 71L, app.smallthings.email.compat.html.cleaner.ReaderHtmlCache.shared.currentGeneration(),
            HtmlSettings(useDarkMode = false, useFixedWidthFont = false), account.showPictures, true,
        )
        var blockingReads = 0
        whenever(accounts.findById(account.id)).thenAnswer { blockingReads++; null }
        whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(null)
        whenever(loaderFactory.isCurrentReaderImagePolicy(policy)).thenAnswer { factory.isCurrentReaderImagePolicy(policy) }
        whenever(loaderFactory.currentPressedAccount(policy)).thenAnswer { factory.currentPressedAccount(policy) }
        val row = mock<MessageListItem>()
        whenever(row.account).thenReturn(account)
        whenever(row.messageReference).thenReturn(reference)
        whenever(row.databaseId).thenReturn(policy.databaseId)
        whenever(row.folderId).thenReturn(reference.folderId)
        whenever(row.threadCount).thenReturn(1)
        val info = MessageListInfo(listOf(row), false, false, false, false)
        val parent = spy(MessageViewContainerFragment())
        doReturn(info).whenever(parent).currentMessageList
        ReflectionHelpers.setField(parent, "messageReference", reference)
        ReflectionHelpers.setField(parent, "isActive", true)
        ReflectionHelpers.setField(parent, "viewStateRestored", true)
        parent.publishPreparedImagePolicy(policy)
        assertEquals("Pager publication must not enter the blocking account store", 0, blockingReads)
        verify(accounts).tryGetLoadedAccount(account.id)
        assertNull(ReflectionHelpers.getField<PreparedReaderImagePolicy?>(parent, "preparedImagePolicy"))
    }

    private enum class HeaderLayoutChange { NONE, PART, GENERATION, BACK, ROTATION, THEME }

    @Test
    fun selectedPlainHeaderLaysOutThePressedRendererUnderItsFinalParentBeforeDecoding() =
        exercise(focusWindow = true) { checkPressedHeaderLayout(HeaderLayoutChange.NONE) }

    @Test
    fun replacementPartCannotRevealAnEarlyPressedLayout() =
        exercise(focusWindow = true) { checkPressedHeaderLayout(HeaderLayoutChange.PART) }

    @Test
    fun changedGenerationCannotRevealAnEarlyPressedLayout() =
        exercise(focusWindow = true) { checkPressedHeaderLayout(HeaderLayoutChange.GENERATION) }

    @Test
    fun retiringSelectedPressRemovesEarlyParentAndIgnoresLateCommit() =
        exercise(focusWindow = true) { checkPressedHeaderLayout(HeaderLayoutChange.BACK) }

    @Test
    fun readerConfigurationChangeRetiresTheEarlyParentBeforeDecode() =
        exercise(focusWindow = true) { checkPressedHeaderLayout(HeaderLayoutChange.ROTATION) }

    @Test
    fun readerNightModeChangeRetiresTheEarlyParentBeforeDecode() =
        exercise(focusWindow = true) { checkPressedHeaderLayout(HeaderLayoutChange.THEME) }

    private enum class PassiveCommit { BEFORE_HEADER, AFTER_HEADER, AFTER_LAYOUT, NEVER, RETIRED, REPLACED }

    @Test
    fun submittedPressLaidOutBeforeItsMatchingCommitCanUseTheSelectedFence() =
        exercise(focusWindow = true) { checkPressedHeaderLayout(HeaderLayoutChange.NONE, PassiveCommit.AFTER_LAYOUT) }

    @Test
    fun submittedPressCommittingBeforeItsNaturalLayoutUsesTheSameSelectedFence() =
        exercise(focusWindow = true) { checkPressedHeaderLayout(HeaderLayoutChange.NONE, PassiveCommit.AFTER_HEADER) }

    @Test
    fun uncommittedPressImmediatelyReloadsAndRejectsWrongAndLateCommits() =
        exercise(focusWindow = true) { checkPressedHeaderLayout(HeaderLayoutChange.NONE, PassiveCommit.NEVER) }

    @Test
    fun retiringSubmittedPressAfterLayoutRejectsItsLateMatchingCommit() =
        exercise(focusWindow = true) { checkPressedHeaderLayout(HeaderLayoutChange.NONE, PassiveCommit.RETIRED) }

    @Test
    fun newNavigationCannotUseAnotherNavigationsEarlyGeometry() =
        exercise(focusWindow = true) { checkPressedHeaderLayout(HeaderLayoutChange.NONE, PassiveCommit.REPLACED) }

    private fun Session.checkPressedHeaderLayout(change: HeaderLayoutChange, commit: PassiveCommit = PassiveCommit.BEFORE_HEADER) {
        org.mockito.Mockito.mockStatic(androidx.webkit.WebViewFeature::class.java).use {
            val pool = ReaderBodyPool(host)
            val context = object : android.content.ContextWrapper(host), ReaderBodyPool.Owner {
                override val readerBodyPool = pool
            }
            val inflater = LayoutInflater.from(host).cloneInContext(context)
            ReflectionHelpers.setField(top, "layoutInflater", inflater)
            val list = FrameLayout(context)
            val stage = host.findViewById<FrameLayout>(android.R.id.content)
            stage.addView(list, FrameLayout.LayoutParams(320, 480))
            val generation = app.smallthings.email.compat.html.cleaner.ReaderHtmlCache.shared.currentGeneration()
            val row = mock<MessageListItem>()
            whenever(row.messageReference).thenReturn(reference)
            whenever(row.account).thenReturn(account)
            whenever(row.databaseId).thenReturn(31)
            val policy = PreparedReaderImagePolicy(reference, 31, 32, generation, HtmlSettings(false, false),
                account.showPictures, false)
            val config = mock<WebViewConfigProvider>()
            whenever(config.createForMessageView()).thenReturn(app.smallthings.email.legacy.view.WebViewConfig(false, false, 100))
            loadKoinModules(module {
                single<WebViewConfigProvider> { config }
                single<app.smallthings.email.feature.mail.message.reader.api.css.CssVariableNameProvider> {
                    object : app.smallthings.email.feature.mail.message.reader.api.css.CssVariableNameProvider {
                        override val blockquoteDefaultBorderLeftColor = "--quote-border"
                    }
                }
            })
            whenever(loaderFactory.currentPressedAccount(policy)).thenReturn(account)
            val folder = mock<app.smallthings.email.legacy.mailstore.LocalFolder>()
            whenever(folder.databaseId).thenReturn(reference.folderId)
            whenever(localMessage.folder).thenReturn(folder)
            whenever(localMessage.accountId).thenReturn(reference.accountId)
            whenever(localMessage.uid).thenReturn(reference.uid)
            whenever(localMessage.databaseId).thenReturn(31)
            whenever(localMessage.messagePartId).thenReturn(32)
            whenever(localMessage.isMimeType("text/plain")).thenReturn(true)
            whenever(localMessage.isSet(app.smallthings.email.core.common.mail.Flag.X_DOWNLOADED_FULL)).thenReturn(true)
            val html = "<html><head>" + app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot.HEAD_PREFIX_HTML +
                "</head><body><pre>Selected prepared plain mail</pre></body></html>"
            val parent = MessageViewContainerFragment.newInstance(reference, false)
            ReflectionHelpers.setField(parent, "messageReference", reference)
            val previous = reader.parentFragment
            startReader()
            ReflectionHelpers.setField(reader, "mParentFragment", parent)
            val press = PressedReaderDocument(pool, row, generation)
            try {
                pool.warm()
                press.stage(list, 320, 480, html, policy, config)
                parent.holdPressedRenderer(press)
                val renderer = list.getChildAt(0) as NativeMessageBodyView
                // The host provider's delegate does not measure HTML. Give its real View a natural content height.
                renderer.minimumHeight = 96
                advance(32)
                assertTrue(renderer.isAttachedToWindow && renderer.isLaidOut && renderer.width == 320)
                val passive = checkNotNull(renderer.submission())
                assertTrue(passive.html.contains("Selected prepared plain mail"))
                if (commit == PassiveCommit.BEFORE_HEADER) {
                    passive.finish()
                    assertNotNull(renderer.committedPreview)
                } else {
                    assertNull(renderer.committedPreview)
                }
                top.setCompactActions(true)
                top.presentPendingBody()
                callbacks.onMessageDataLoadFinished(localMessage)
                if (commit == PassiveCommit.AFTER_HEADER) passive.finish()
                advance(32)
                val frame = top.findViewById<FrameLayout>(R.id.message_container)
                val body = frame.getChildAt(0) as? MessageContainerView
                if (commit != PassiveCommit.BEFORE_HEADER) {
                    assertTrue("The selected header must lay out the submitted press before its worker completes",
                        body != null && renderer.parent === body)
                } else {
                    assertTrue("The actual selected header must mount its committed renderer under the final body before decode",
                        body != null && renderer.parent === body)
                }
                val decor = host.window.decorView
                decor.measure(View.MeasureSpec.makeMeasureSpec(decor.width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(decor.height, View.MeasureSpec.EXACTLY))
                decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
                assertTrue("Reparented reader geometry w=${renderer.width} h=${renderer.height} requested=${renderer.isLayoutRequested}",
                    renderer.isLaidOut && renderer.width > 0 && renderer.height > 0 && !renderer.isLayoutRequested)
                assertEquals(0, animator.displayedChild)
                assertFalse(top.hasDisplayedMessageBody())
                assertEquals(View.INVISIBLE, renderer.visibility)
                assertFalse(renderer.isFocusable || renderer.isLongClickable)
                assertFalse(renderer.allowsPictures)
                assertTrue(top.findViewById<View>(R.id.reader_pending_body_cover).isShown)
                if (commit == PassiveCommit.RETIRED) {
                    parent.releasePressedRenderer()
                    passive.finish()
                    assertNull(renderer.committedPreview)
                    assertEquals(0, frame.childCount)
                    assertTrue(top.findViewById<View>(R.id.reader_pending_body_cover).isShown)
                    return
                }
                if (commit == PassiveCommit.AFTER_LAYOUT || commit == PassiveCommit.NEVER) {
                    assertNull(renderer.committedPreview)
                    if (commit == PassiveCommit.AFTER_LAYOUT) passive.finish()
                }
                if (commit == PassiveCommit.REPLACED) {
                    renderer.displayPreview(html) {}
                    val replacement = checkNotNull(renderer.submission())
                    assertFalse(passive == replacement)
                    passive.finish()
                    assertNull(renderer.committedPreview)
                    replacement.finish()
                    assertNotNull(renderer.committedPreview)
                }
                when (change) {
                    HeaderLayoutChange.BACK, HeaderLayoutChange.ROTATION, HeaderLayoutChange.THEME -> {
                        if (change == HeaderLayoutChange.BACK) parent.releasePressedRenderer()
                        else top.dispatchConfigurationChanged(android.content.res.Configuration(top.resources.configuration).apply {
                            if (change == HeaderLayoutChange.ROTATION) {
                                orientation = android.content.res.Configuration.ORIENTATION_LANDSCAPE
                            } else {
                                val mask = android.content.res.Configuration.UI_MODE_NIGHT_MASK
                                val night = if (uiMode and mask == android.content.res.Configuration.UI_MODE_NIGHT_YES) {
                                    android.content.res.Configuration.UI_MODE_NIGHT_NO
                                } else android.content.res.Configuration.UI_MODE_NIGHT_YES
                                uiMode = (uiMode and mask.inv()) or night
                            }
                        })
                        assertEquals(0, frame.childCount)
                        assertNull(pool.pressedDocument)
                        passive.finish()
                        assertNull(renderer.committedPreview)
                        assertFalse(top.hasDisplayedMessageBody())
                        return
                    }
                    HeaderLayoutChange.PART -> whenever(localMessage.messagePartId).thenReturn(33)
                    HeaderLayoutChange.GENERATION -> app.smallthings.email.compat.html.cleaner.ReaderHtmlCache.shared.clear()
                    HeaderLayoutChange.NONE -> Unit
                }
                val info = app.smallthings.email.legacy.mailstore.MessageViewInfo(localMessage, false, localMessage,
                    "Selected prepared plain mail", false, html, null, emptyList(), null, null, null, emptyList(), null)
                callbacks.onMessageViewInfoLoadFinished(info)
                assertSame(body, frame.getChildAt(0))
                assertSame(body, renderer.parent)
                assertEquals(View.VISIBLE, renderer.visibility)
                val selected = checkNotNull(renderer.submission())
                assertFalse(passive == selected)
                assertEquals(html, selected.html)
                assertTrue(top.findViewById<View>(R.id.reader_pending_body_cover).isShown)
                passive.finish()
                assertTrue(top.findViewById<View>(R.id.reader_pending_body_cover).isShown)
                selected.finish()
                assertFalse(top.findViewById<View>(R.id.reader_pending_body_cover).isShown)
            } finally {
                parent.releasePressedRenderer()
                top.releaseMessageContent()
                pool.close()
                stage.removeView(list)
                ReflectionHelpers.setField(reader, "mParentFragment", previous)
            }
        }
    }

    private fun Session.startWithPreparedConsent(): PreparedReaderImagePolicy {
        val accounts = org.koin.core.context.GlobalContext.get().get<LegacyAccountManager>()
        val html = HtmlSettings(useDarkMode = false, useFixedWidthFont = false)
        val settings = mock<app.smallthings.email.feature.mail.message.reader.api.html.MessageReaderHtmlSettingsProvider>()
        whenever(settings.create()).thenReturn(html)
        val factory = MessageLoaderHelperFactory(mock(), settings, mock(), accounts, mock())
        val policy = PreparedReaderImagePolicy(reference, 2, 3,
            app.smallthings.email.compat.html.cleaner.ReaderHtmlCache.shared.currentGeneration(), html, account.showPictures, true)
        whenever(localMessage.databaseId).thenReturn(policy.databaseId)
        whenever(localMessage.messagePartId).thenReturn(policy.messagePartId)
        whenever(loaderFactory.isCurrentReaderImagePolicy(policy)).thenAnswer { factory.isCurrentReaderImagePolicy(policy) }
        whenever(loaderFactory.currentPressedAccount(policy)).thenAnswer { factory.currentPressedAccount(policy) }
        val row = mock<MessageListItem>()
        whenever(row.account).thenReturn(account)
        ReflectionHelpers.setField(reader, "pendingRow", row)
        ReflectionHelpers.setField(reader, "pendingImagePolicy", policy)
        top.presentPendingImageConsent(policy.hasExternalImages, policy.showPictures)
        startReader()
        return policy
    }

    @Test
    fun selectedStartupUsesPublishedAccountWithoutEnteringTheBlockingStore() = exercise {
        val accounts = org.koin.core.context.GlobalContext.get().get<LegacyAccountManager>()
        whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(account)
        whenever(accounts.findById(account.id)).thenAnswer { error("Selected startup entered the blocking store") }
        startReader()
    }

    @Test
    fun selectedStartupYieldsToMainWhileAccountWriterHoldsLock() = exercise {
        verifyContendedReaderStart("current")
    }

    @Test
    fun changedPagerReferenceRejectsTheOutstandingAccountStart() = exercise {
        verifyContendedReaderStart("replaced")
    }

    @Test
    fun destroyedReaderViewRejectsTheOutstandingAccountStart() = exercise {
        verifyContendedReaderStart("destroyed")
    }

    @Test
    fun indexedPolicyRefreshDuringContendedStartupDoesNotUseTheSelectedAccount() = exercise {
        verifyContendedReaderStart("policy")
    }

    @Test
    fun canceledPendingStartCannotAttachAfterReturningToSameReader() = exercise {
        verifyContendedReaderStart("return")
    }

    @Test
    fun missingAccountAtSelectedBootstrapShowsRetryAndClearsThePreviousMessage() = exercise {
        verifyContendedReaderStart("missing")
    }

    @Test
    fun missingAccountResultCannotShowFailureOnARetiredSelection() = exercise {
        verifyContendedReaderStart("missing-retired")
    }

    private fun Session.verifyContendedReaderStart(outcome: String) {
        val accounts = org.koin.core.context.GlobalContext.get().get<LegacyAccountManager>()
        val parent = mock<MessageViewContainerFragment>()
        whenever(parent.messageReference).thenReturn(reference)
        ReflectionHelpers.setField(reader, "mParentFragment", parent)
        val lock = java.util.concurrent.locks.ReentrantLock()
        val held = CountDownLatch(1)
        val unlock = CountDownLatch(1)
        val lookupStarted = CountDownLatch(1)
        val lookupReturned = CountDownLatch(1)
        val writer = Thread {
            lock.lock()
            try {
                held.countDown()
                check(unlock.await(10, TimeUnit.SECONDS))
            } finally { lock.unlock() }
        }
        whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(null)
        whenever(accounts.findById(account.id)).thenAnswer {
            check(Looper.myLooper() != Looper.getMainLooper()) { "Selected startup queried the blocking store on main" }
            lookupStarted.countDown()
            lock.lock()
            try {
                account.takeUnless { outcome == "missing" || outcome == "missing-retired" }
            } finally {
                lock.unlock()
                lookupReturned.countDown()
            }
        }
        val callbacksDrained = CountDownLatch(1)
        writer.start()
        try {
            assertTrue(held.await(3, TimeUnit.SECONDS))
            fun begin() = ReflectionHelpers.callInstanceMethod<Unit>(reader, "startReaderLoad")
            begin()
            val pending = ReflectionHelpers.getField<kotlinx.coroutines.Job>(reader, "readerAccountJob")
            begin()
            android.os.Handler(Looper.getMainLooper()).post { callbacksDrained.countDown() }
            advance(0)
            assertTrue(lookupStarted.await(3, TimeUnit.SECONDS))
            if (outcome == "policy") {
                val row = mock<MessageListItem>()
                whenever(row.account).thenReturn(account)
                val policy = PreparedReaderImagePolicy(reference, 2, 3,
                    app.smallthings.email.compat.html.cleaner.ReaderHtmlCache.shared.currentGeneration(),
                    HtmlSettings(useDarkMode = false, useFixedWidthFont = false), account.showPictures, true)
                ReflectionHelpers.setField(reader, "pendingRow", row)
                ReflectionHelpers.setField(reader, "pendingImagePolicy", policy)
                whenever(loaderFactory.currentPressedAccount(policy)).thenReturn(null)
                reader.refreshLoadingHeader(null)
                verify(loaderFactory).currentPressedAccount(policy)
                assertNull(ReflectionHelpers.getField<PreparedReaderImagePolicy?>(reader, "pendingImagePolicy"))
                assertFalse(reader.readerLoadStarted)
            }
            assertEquals(0L, callbacksDrained.count)
            verifyReaderNeverStarted()
            if (outcome == "replaced" || outcome == "missing-retired") {
                whenever(parent.messageReference).thenReturn(MessageReference(reference.accountId, reference.folderId, "replacement"))
            } else if (outcome == "missing") {
                ReflectionHelpers.setField(reader, "message", localMessage)
            } else if (outcome == "destroyed") {
                reader.onDestroyView()
                ReflectionHelpers.setField(reader, "mView", null)
            }
            if (outcome == "return") {
                reader.pauseSelectedFrame()
                assertFalse(reader.readerLoadStarted)
                whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(account)
                begin()
                verifySingleReaderStart()
            }
            unlock.countDown()
            assertTrue(lookupReturned.await(3, TimeUnit.SECONDS))
            // The worker has returned from the mock, but its main continuation may still be queued.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (!pending.isCompleted && System.nanoTime() < deadline) {
                advance(1)
                Thread.sleep(1)
            }
            assertTrue("Reader start continuation did not finish", pending.isCompleted)
            if (outcome in setOf("current", "policy", "return")) verifySingleReaderStart() else {
                assertFalse(reader.readerLoadStarted)
                verifyReaderNeverStarted()
            }
            verify(accounts, times(1)).findById(account.id)
            if (outcome == "missing") {
                assertFalse(pending.isCancelled)
                assertNull(ReflectionHelpers.getField<LocalMessage?>(reader, "message"))
                val retry = animator.currentView.findViewById<View>(R.id.reader_load_failure_retry)
                assertNotNull(retry)
                assertEquals(host.getString(R.string.status_loading_error),
                    animator.currentView.findViewById<NativeXmlTextView>(R.id.reader_load_failure_message).text.toString())
                whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(account)
                begin()
                verifyReaderNeverStarted()
                assertTrue(retry.performClick())
                retry.performClick()
                verifySingleReaderStart()
                verifyNoAttachedReaderRetry()
            } else if (outcome == "missing-retired") {
                assertNull(animator.currentView.findViewById<View>(R.id.reader_load_failure_retry))
            }
        } finally {
            unlock.countDown()
            writer.join(3_000)
            ReflectionHelpers.setField(reader, "mParentFragment", null)
        }
    }

    @Test
    fun selectedHeaderDeliversWhileAnAccountWriterHoldsItsLock() = exercise(isFinishedSetup = true) {
        startWithPreparedConsent()
        val accounts = org.koin.core.context.GlobalContext.get().get<LegacyAccountManager>()
        val lock = java.util.concurrent.locks.ReentrantLock()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val writer = Thread {
            lock.lock()
            try {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            } finally {
                lock.unlock()
            }
        }
        var blockingReads = 0
        whenever(accounts.findById(account.id)).thenAnswer {
            blockingReads++
            lock.lock()
            try { account } finally { lock.unlock() }
        }
        whenever(accounts.tryGetLoadedAccount(account.id)).thenAnswer {
            if (!lock.tryLock()) null else try { account } finally { lock.unlock() }
        }
        writer.start()
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            callbacks.onMessageDataLoadFinished(localMessage)
            assertEquals("Selected header entered the blocking account store for pending image consent", 0, blockingReads)
            assertTrue(lock.isLocked)
            assertNull(ReflectionHelpers.getField<PreparedReaderImagePolicy?>(reader, "pendingImagePolicy"))
        } finally {
            release.countDown()
            writer.join(5_000)
        }
        assertFalse(writer.isAlive)
        val decoded = decodedBody()
        callbacks.onMessageViewInfoLoadFinished(decoded)
        assertSame(decoded, currentDecodedMessage())
        verify(webView, never()).showPictures()
    }

    @Test
    fun selectedPendingConsentRetainsOnlyTheSamePublishedAccount() = exercise(isFinishedSetup = true) {
        val policy = startWithPreparedConsent()
        val accounts = org.koin.core.context.GlobalContext.get().get<LegacyAccountManager>()
        whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(account)
        reader.revalidatePendingImagePolicy()
        callbacks.onMessageDataLoadFinished(localMessage)
        assertSame(policy, ReflectionHelpers.getField<PreparedReaderImagePolicy?>(reader, "pendingImagePolicy"))
        val replacement = account.copy()
        assertEquals(account, replacement)
        assertNotSame(account, replacement)
        whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(replacement)
        reader.revalidatePendingImagePolicy()
        assertNull(ReflectionHelpers.getField<PreparedReaderImagePolicy?>(reader, "pendingImagePolicy"))
        verify(webView, never()).showPictures()
    }

    @Test
    fun selectedHeaderWithAReplacementPartDropsPendingConsent() = exercise {
        val projection = PreparedReaderImagePolicy(
            reference, 2, 3, 1, HtmlSettings(useDarkMode = false, useFixedWidthFont = false),
            ShowPictures.NEVER, true,
        )
        whenever(loaderFactory.isCurrentReaderImagePolicy(projection)).thenReturn(true)
        whenever(loaderFactory.currentPressedAccount(projection)).thenReturn(account)
        whenever(localMessage.databaseId).thenReturn(projection.databaseId)
        whenever(localMessage.messagePartId).thenReturn(projection.messagePartId + 1)
        ReflectionHelpers.setField(reader, "pendingImagePolicy", projection)
        top.findViewById<MessageHeader>(R.id.header_container).apply {
            visibility = View.VISIBLE
            bindAccountIndicator(account, true)
        }
        top.presentPendingImageConsent(true, ShowPictures.NEVER)
        val pending = top.findViewById<View>(R.id.show_pictures)
        top.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        top.layout(0, 0, 320, 480)
        assertTrue(pending.isShown)

        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)

        assertEquals(0, animator.displayedChild)
        assertFalse(pending.isShown)
    }

    private fun Session.assertPreparedRemoteConsentGeometry(
        captureState: (String) -> Unit = {},
        verifyPending: () -> Unit = {},
    ) {
        val realHeader = top.findViewById<MessageHeader>(R.id.header_container)
        val slot = top.findViewById<View>(R.id.reader_body_slot)
        realHeader.visibility = View.VISIBLE
        top.setShowAccountIndicator(true)
        realHeader.bindAccountIndicator(account, true)
        fun bodyTop(): Int {
            top.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
            )
            top.layout(0, 0, 320, 480)
            return slot.top
        }

        val unpreparedTop = bodyTop()
        val html = "<p>Pending body</p><img src='https://fixture.invalid/image.png'>"
        val decoded = decodedBody(html = html)
        val projection = PreparedReaderImagePolicy(
            reference, 2, 3, 1, HtmlSettings(useDarkMode = false, useFixedWidthFont = false),
            account.showPictures, true,
        )
        whenever(localMessage.databaseId).thenReturn(projection.databaseId)
        whenever(localMessage.messagePartId).thenReturn(projection.messagePartId)
        whenever(loaderFactory.isCurrentReaderImagePolicy(projection)).thenReturn(true)
        whenever(loaderFactory.currentPressedAccount(projection)).thenReturn(account)
        ReflectionHelpers.setField(reader, "pendingImagePolicy", projection)
        assertTrue(decoded.hasExternalImages)
        top.isSelectedReader = { false }
        top.presentPendingImageConsent(decoded.hasExternalImages, account.showPictures)
        val pending = top.findViewById<NativeXmlButton>(R.id.show_pictures)
        val preparedTop = bodyTop()
        assertTrue(preparedTop > unpreparedTop)
        assertTrue(pending.isShown)
        assertFalse(pending.isClickable)
        assertFalse(pending.isEnabled || pending.isFocusable)
        pending.performClick()
        verifyPending()
        captureState("projected")

        top.isSelectedReader = { true }
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        advance(16)
        assertEquals(0, animator.displayedChild)
        assertEquals(preparedTop, bodyTop())
        assertTrue(pending.isShown)
        assertFalse(pending.isEnabled || pending.isClickable)
        pending.performClick()
        verifyPending()

        callbacks.onMessageViewInfoLoadFinished(decoded)
        assertEquals(preparedTop, bodyTop())
        assertSame(pending, top.findViewById(R.id.show_pictures))
        assertTrue(pending.isShown && pending.isEnabled && pending.isClickable)
        assertTrue(content.hasHiddenExternalImages)
        captureState("selected-blocked")
    }

    @Test
    @Config(sdk = [28, 35])
    fun detachedPendingCoverGetsItsWindowPaletteAtHostPreDraw() = exercise {
        val holder = FrameLayout(host)
        host.addContentView(holder, FrameLayout.LayoutParams(320, 480))
        try {
            val paletteReadsByTheme = mutableListOf<List<String>>()
            val resolvedPalettes = mutableListOf<Long>()
            var retainedInflatedBackgrounds = true
            for (theme in listOf(ThemeR.style.Theme2_Main_Light, ThemeR.style.Theme2_Main_Dark)) {
                val paletteReads = mutableListOf<String>()
                var observePalette = false
                val context = object : ContextThemeWrapper(host, theme) {
                    override fun getTheme(): android.content.res.Resources.Theme {
                        if (observePalette) {
                            // The real window resolver reads isLightTheme exactly once.
                            val stack = Thread.currentThread().stackTrace
                            val themeRead = stack.any {
                                it.className.endsWith(".NativeThemeKt") && it.methodName == "nativeThemeIsDark"
                            }
                            val windowResolve = stack.any {
                                it.className.endsWith(".ReverbUiEnvironmentKt") && it.methodName == "reverbUiEnvironment"
                            }
                            if (themeRead && windowResolve) {
                                stack.firstOrNull { it.className == MessageTopView::class.java.name }?.let {
                                    paletteReads.add(it.methodName.substringBefore('$'))
                                }
                            }
                        }
                        return super.getTheme()
                    }
                }
                val frame = LayoutInflater.from(context).inflate(R.layout.message, holder, false) as MessageTopView
                val cover = frame.findViewById<TextView>(R.id.reader_pending_body_cover)
                val inflatedBackground = cover.background
                observePalette = true
                frame.presentPendingBody()
                val detachedBackground = cover.background
                assertFalse(frame.isAttachedToWindow)
                assertEquals(View.VISIBLE, cover.visibility)
                assertTrue(cover.text.isNullOrEmpty())

                holder.addView(frame)
                observePalette = false
                assertTrue(frame.isAttachedToWindow)
                val ui = context.reverbUiEnvironment()
                val expected = ui.appearance.backdrops.pageBackground(ui.colors).paintedTextSurface
                resolvedPalettes.add(expected)
                frame.measure(
                    View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
                )
                frame.layout(0, 0, 320, 480)
                val observer = frame.viewTreeObserver
                var observedPreDraw = false
                val checkPaint = ViewTreeObserver.OnPreDrawListener {
                    val page = frame.background as NoiseDrawable
                    val pending = cover.background as NoiseDrawable
                    assertTrue(cover.isShown)
                    assertEquals(expected, pending.paintedTextSurface)
                    assertEquals(page.paintedTextSurface, pending.paintedTextSurface)
                    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, cover.importantForAccessibility)
                    assertFalse(cover.isFocusable)
                    val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                    try {
                        cover.draw(Canvas(bitmap))
                        assertEquals(255, Color.alpha(bitmap.getPixel(16, 16)))
                    } finally {
                        bitmap.recycle()
                    }
                    observedPreDraw = true
                    true
                }
                observer.addOnPreDrawListener(checkPaint)
                try {
                    observer.dispatchOnPreDraw()
                    assertTrue(observedPreDraw)
                    paletteReadsByTheme.add(paletteReads.toList())
                    retainedInflatedBackgrounds = retainedInflatedBackgrounds && inflatedBackground === detachedBackground
                } finally {
                    observer.removeOnPreDrawListener(checkPaint)
                    holder.removeView(frame)
                }
            }
            assertTrue("The host exercised both real palette modes", resolvedPalettes[0] != resolvedPalettes[1])
            assertEquals(
                "Resolve the pending background once in the window's attachment pass",
                listOf(listOf("bindNativePalette"), listOf("bindNativePalette")),
                paletteReadsByTheme,
            )
            assertTrue(retainedInflatedBackgrounds)
        } finally {
            (holder.parent as ViewGroup).removeView(holder)
        }
    }

    @Test
    @Config(sdk = [28, 35])
    fun attachedPendingCoverRetainsItsBindingAcrossReattachmentAndThemeChange() = exercise {
        val holder = FrameLayout(host)
        host.addContentView(holder, FrameLayout.LayoutParams(320, 480))
        try {
            val context = ContextThemeWrapper(host, ThemeR.style.Theme2_Main_Light)
            val frame = LayoutInflater.from(context).inflate(R.layout.message, holder, false) as MessageTopView
            holder.addView(frame)
            assertTrue(frame.isAttachedToWindow)
            frame.presentPendingBody()
            val cover = frame.findViewById<TextView>(R.id.reader_pending_body_cover)
            val retained = cover.background as NoiseDrawable
            val page = frame.background as NoiseDrawable
            val light = retained.paintedTextSurface
            assertEquals(page.paintedTextSurface, light)
            holder.removeView(frame)
            assertFalse(frame.isAttachedToWindow)

            context.setTheme(ThemeR.style.Theme2_Main_Dark)
            holder.addView(frame)
            assertTrue(frame.isAttachedToWindow)
            assertTrue(cover.isShown)
            assertSame(retained, cover.background)
            val ui = context.reverbUiEnvironment()
            val dark = ui.appearance.backdrops.pageBackground(ui.colors).paintedTextSurface
            assertTrue(light != dark)
            assertEquals("The cover can draw in Dark before the attached parent transition finishes",
                dark, retained.paintedTextSurface)
            assertSame(page, frame.background)

            // The current range already includes the new grain even when the fill is still changing.
            val initial = page.paintedTextSurface
            val pageBinding = ReflectionHelpers.getField<NativeBackdropBinding>(frame, "pageBackdrop")
            val motion = ReflectionHelpers.getField<ViewColorTransition>(pageBinding, "motion")
            val state = ReflectionHelpers.getField<ColorTransition>(motion, "state")
            val epoch = ReflectionHelpers.getField<Long?>(state, "lastFrame")
            if (state.running) {
                assertTrue(initial != dark)
                // As in the toolbar test, drive the retained callback in the System.nanoTime epoch.
                val start = requireNotNull(epoch) { "An active native transition must have a clock" }
                val choreographer = Choreographer.getInstance()
                try {
                    choreographer.removeFrameCallback(motion)
                    motion.doFrame(start + ColorTransition.DURATION_NANOS / 2)
                    assertTrue(motion.isInterpolating)
                    assertTrue(page.paintedTextSurface != initial && page.paintedTextSurface != dark)
                    assertEquals(dark, retained.paintedTextSurface)
                    choreographer.removeFrameCallback(motion)
                    motion.doFrame(start + 8 * ColorTransition.DURATION_NANOS)
                } finally {
                    choreographer.removeFrameCallback(motion)
                }
                println("Reattached pending cover: retained page transition interpolated")
            } else {
                assertEquals(dark, initial)
                assertNull(epoch)
                println("Reattached pending cover: retained page transition already settled")
            }
            assertFalse(state.running)
            assertEquals(dark, page.paintedTextSurface)
            frame.retirePendingBody()
            assertEquals(View.GONE, cover.visibility)
            frame.presentPendingBody()
            assertSame(retained, cover.background)
            assertTrue(cover.isShown)
            assertTrue(cover.text.isNullOrEmpty())
        } finally {
            (holder.parent as ViewGroup).removeView(holder)
        }
    }

    @Test
    fun pendingBodyUsesAnOpaquePageUntilTheOwnedVisualHandoff() = exercise {
        val cover = top.findViewById<TextView>(R.id.reader_pending_body_cover)
        val slot = top.findViewById<View>(R.id.reader_body_slot)
        top.presentPendingBody()
        fun firstLayout(height: Int) {
            top.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            top.layout(0, 0, 320, height)
            val scroll = top.findViewById<View>(R.id.message_scrollview)
            assertTrue(scroll.height > slot.top)
            assertEquals(scroll.height - slot.top, slot.height)
            assertEquals(slot.height, cover.height)
        }
        firstLayout(480)
        // The remainder row belongs outside the ScrollView and reduces the actual available viewport.
        top.addView(View(host), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 64))
        firstLayout(360)
        assertSame(slot, cover.parent)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, animator.importantForAccessibility)
        assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, animator.descendantFocusability)
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, cover.layoutParams.height)
        assertTrue(cover.text.isNullOrEmpty())
        assertNotNull(cover.background)
        val target = android.graphics.Bitmap.createBitmap(32, 32, android.graphics.Bitmap.Config.ARGB_8888)
        cover.background.setBounds(0, 0, 32, 32)
        cover.background.draw(android.graphics.Canvas(target))
        assertEquals(255, android.graphics.Color.alpha(target.getPixel(16, 16)))
        val background = cover.background
        top.presentPendingBody()
        assertSame(background, cover.background)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, cover.importantForAccessibility)
        assertFalse(cover.isFocusable)
        cover.visibility = View.INVISIBLE
        top.restorePendingBodyCover()
        assertEquals(View.VISIBLE, cover.visibility)
        top.retirePendingBody()
        top.restorePendingBodyCover()
        assertEquals(View.GONE, cover.visibility)
        assertEquals(0, slot.minimumHeight)
    }

    @Test
    fun fullscreenAttachmentSummaryCannotMoveTheVisiblePendingBodyOrigin() = exercise {
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        top.isSelectedReader = { true }
        val header = top.findViewById<MessageHeader>(R.id.header_container)
        top.messageHeaderView = header
        populateConsentFixtureHeader(header)
        header.visibility = View.VISIBLE
        top.presentPendingBody()
        val cover = top.findViewById<View>(R.id.reader_pending_body_cover)
        val slot = top.findViewById<View>(R.id.reader_body_slot)
        fun measure() {
            top.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            top.layout(0, 0, 320, 480)
        }
        measure()
        assertTrue(cover.isShown)
        val pendingTop = slot.top

        val readerHost = mock<MessageHomeActivity>()
        whenever(readerHost.usesFullscreenReaderToolbar()).thenReturn(true)
        whenever(readerHost.window).thenReturn(host.window)
        whenever(readerHost.getSystemService(Context.INPUT_METHOD_SERVICE))
            .thenReturn(host.getSystemService(Context.INPUT_METHOD_SERVICE))
        val page = spy(reader)
        doReturn(top).whenever(page).view
        doReturn(readerHost).whenever(page).activity
        val attachment = app.smallthings.email.legacy.mailstore.AttachmentViewInfo(
            "text/plain", "fixture.txt", 12,
            android.net.Uri.parse("content://fixture.invalid/reader-attachment"), false, null, false,
        )
        val info = decodedBody(attachments = listOf(attachment))
        ReflectionHelpers.callInstanceMethod<Unit>(
            page, "showMessage", ReflectionHelpers.ClassParameter.from(MessageViewInfo::class.java, info),
        )
        measure()
        assertTrue("The existing cover still owns loading presentation", cover.isShown)
        assertEquals("Decoded attachment metadata must not move the visible fullscreen body cover", pendingTop, slot.top)

        val completion = captureCompletion(currentBodyRenderer(), "<p>Body</p>")
        completion.onFinished(null)
        measure()
        assertEquals(View.GONE, cover.visibility)
        assertEquals("The authoritative body keeps the original origin", pendingTop, slot.top)
    }


    @Test
    fun replacedFullscreenAttachmentMenuAndSheetCannotActOnTheNewOwner() = exercise {
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        top.isSelectedReader = { true }
        val readerHost = mock<MessageHomeActivity>()
        whenever(readerHost.usesFullscreenReaderToolbar()).thenReturn(true)
        whenever(readerHost.window).thenReturn(host.window)
        whenever(readerHost.getSystemService(Context.INPUT_METHOD_SERVICE))
            .thenReturn(host.getSystemService(Context.INPUT_METHOD_SERVICE))
        val page = spy(reader)
        doReturn(top).whenever(page).view
        doReturn(readerHost).whenever(page).activity
        val menu = PopupMenu(host, top).menu
        fun prepare() = ReflectionHelpers.callInstanceMethod<Unit>(
            page, "prepareAttachmentMenu", ReflectionHelpers.ClassParameter.from(Menu::class.java, menu),
        )
        fun setOwner(info: MessageViewInfo) {
            ReflectionHelpers.callInstanceMethod<Unit>(
                page, "bindDecodedMessageInfo", ReflectionHelpers.ClassParameter.from(MessageViewInfo::class.java, info),
            )
            ReflectionHelpers.callInstanceMethod<Unit>(
                page, "showMessage", ReflectionHelpers.ClassParameter.from(MessageViewInfo::class.java, info),
            )
            prepare()
        }
        fun attachment(name: String, inline: Boolean = false) =
            app.smallthings.email.legacy.mailstore.AttachmentViewInfo(
                "text/plain", name, 12, android.net.Uri.parse("content://fixture.invalid/$name"), inline, null, false,
            )

        prepare()
        assertEquals(0, menu.size())
        setOwner(decodedBody(attachments = listOf(attachment("inline.txt", inline = true))))
        assertEquals("An inline-only document has no overflow action", 0, menu.size())
        setOwner(decodedBody(attachments = listOf(attachment("first.txt"))))
        val oldItem = menu.getItem(0)
        assertEquals("1 attachment", oldItem.title.toString())
        assertTrue(menu.performIdentifierAction(oldItem.itemId, 0))
        val sheetFlow = ReflectionHelpers.getField<kotlinx.coroutines.flow.StateFlow<Any?>>(
            page, "attachmentListBottomSheetState",
        )
        val originalSheet = checkNotNull(sheetFlow.value)
        val originalDialog = android.app.Dialog(host)
        ReflectionHelpers.setField(page, "visibleAttachmentSheet", originalSheet)
        ReflectionHelpers.setField(page, "readerDialog", originalDialog)
        fun sheetAdmitted(): Boolean = ReflectionHelpers.callInstanceMethod(
            page, "admitsAttachmentSheet",
            ReflectionHelpers.ClassParameter.from(originalSheet.javaClass, originalSheet),
            ReflectionHelpers.ClassParameter.from(android.app.Dialog::class.java, originalDialog),
        )
        assertTrue(sheetAdmitted())

        setOwner(decodedBody(attachments = listOf(attachment("second.txt"), attachment("third.txt"))))
        assertNull("Decoded owner replacement retires the sheet", sheetFlow.value)
        assertNull(ReflectionHelpers.getField<android.app.Dialog?>(page, "readerDialog"))
        assertFalse(sheetAdmitted())
        assertNull(menu.findItem(oldItem.itemId))
        assertFalse("A retained popup's old ID cannot open the replacement list", menu.performIdentifierAction(oldItem.itemId, 0))

        val freshItem = menu.getItem(0)
        assertTrue(freshItem.itemId != oldItem.itemId)
        assertEquals("2 attachments", freshItem.title.toString())
        assertTrue(menu.performIdentifierAction(freshItem.itemId, 0))
        assertNotNull(sheetFlow.value)
        assertFalse(sheetAdmitted())

        page.setMenuVisibility(false)
        assertNull("Deselection retires the attachment sheet", sheetFlow.value)
        assertFalse(menu.performIdentifierAction(freshItem.itemId, 0))
    }

    @Test
    fun bulkPickerCannotSaveANewlyDecodedAttachmentAfterRemainderReplacement() = exercise {
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        fun attachment(id: String) = app.smallthings.email.legacy.mailstore.AttachmentViewInfo(
            "application/pdf", "$id.pdf", 12, android.net.Uri.parse("content://fixture-attachments/$id"), false, null, true,
        )
        fun body(vararg parts: app.smallthings.email.legacy.mailstore.AttachmentViewInfo) = MessageViewInfo(
            localMessage, false, null, "Fixture", false, "<p>Body</p>", null, parts.asList(), null, null, null, null, null,
        )
        val first = attachment("first")
        val original = body(first)
        val replacement = body(first, attachment("second"))
        val picker = mock<androidx.activity.result.ActivityResultLauncher<android.net.Uri?>>()
        ReflectionHelpers.setField(reader, "openDocumentTreeLauncher", picker)
        ReflectionHelpers.setField(reader, "mMessageViewInfo", original)
        reader.onSaveAllAttachments()
        verify(picker).launch(null)
        val pending = checkNotNull(ReflectionHelpers.getField<ReaderDocumentRequest?>(reader, "pendingDocumentRequest"))
        val directory = android.net.Uri.parse("content://fixture-documents/tree/destination")
        for (request in listOf(pending, checkNotNull(ReaderDocumentRequest.fromBundle(pending.toBundle())))) {
            val returning = request.withDestination(directory)
            assertEquals(ReaderDocumentRequest.Resolution.SaveAttachments(listOf(first), directory),
                returning.resolve(reference, original, loadFailed = false))
            assertEquals(ReaderDocumentRequest.Resolution.Unavailable,
                returning.resolve(reference, replacement, loadFailed = false))
        }
    }

    @Test
    fun matchingAuthoritativeFenceUncoversBodyBeforeDeferredAttachmentAndNeighborWork() = exercise {
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        top.presentPendingBody()
        callbacks.onMessageViewInfoLoadFinished(decodedBody())
        val cover = top.findViewById<View>(R.id.reader_pending_body_cover)
        val completion = captureCompletion(webView, "<p>Body</p>")
        assertTrue(cover.isShown)
        assertTrue(cover.isShown)
        val observer = mock<android.view.ViewTreeObserver>()
        val before = argumentCaptor<android.view.ViewTreeObserver.OnPreDrawListener>()
        whenever(observer.isAlive).thenReturn(true)
        whenever(webView.viewTreeObserver).thenReturn(observer)
        whenever(webView.windowToken).thenReturn(android.os.Binder())
        whenever(webView.isAttachedToWindow).thenReturn(true)
        whenever(webView.isHardwareAccelerated).thenReturn(true)
        whenever(webView.isShown).thenReturn(true)
        whenever(webView.hasWindowFocus()).thenReturn(true)
        whenever(webView.getGlobalVisibleRect(any())).thenReturn(true)
        completion.onFinished(null)
        assertEquals("The next draw already owns the authoritative body", View.GONE, cover.visibility)
        assertFalse("Neighbor preparation is still deferred", reader.bodyPresented)
        assertNotNull(ReflectionHelpers.getField<Any?>(content, "pendingAttachmentRender"))
        val commit = argumentCaptor<Runnable>()
        verify(observer).addOnPreDrawListener(before.capture())
        before.firstValue.onPreDraw()
        verify(observer).registerFrameCommitCallback(commit.capture())
        advance(32)
        assertFalse("Animation callbacks do not submit a window frame", reader.bodyPresented)
        assertNotNull(ReflectionHelpers.getField<Any?>(content, "pendingAttachmentRender"))
        commit.firstValue.run()
        advance(1)
        assertNull("A submitted frame consumes pending attachments",
            ReflectionHelpers.getField<Any?>(content, "pendingAttachmentRender"))
        assertTrue("The mounted reader received the deferred body callback", reader.bodyPresented)
    }

    @Test
    fun registeredSelectedPageMayTakePureProjectionBeforeResumeWhileNeighborsCannot() = exercise(withRetainedPages = true) {
        val parent = reader.parentFragment as MessageViewContainerFragment
        val neighbor = parent.childFragmentManager.findFragmentByTag("f71002") as MessageViewFragment
        val adapter = ReflectionHelpers.getField<Any>(parent, "mountedAdapter")
        ReflectionHelpers.getField<MessageReaderPager?>(parent, "pager")?.close()
        ReflectionHelpers.setField(parent, "pager", null)
        ReflectionHelpers.setField(parent, "isActive", true)
        ReflectionHelpers.setField(adapter, "mailbox", MessageReaderMailbox(listOf(
            MessageReaderPage(reference, 71001), MessageReaderPage(neighbor.messageReference, 71002),
        )))
        val generation = app.smallthings.email.compat.html.cleaner.ReaderHtmlCache.shared.currentGeneration()
        val window = checkNotNull(host.window.decorView.windowToken)
        val body = decodedBody(html = "<p>Offline receipt</p>")
        val selection = mock<app.smallthings.email.legacy.activity.SelectedReaderBody>()
        whenever(selection.deliveredToPage(body)).thenReturn(true)
        val theme = SelectedReaderTheme(reference, generation, null)
        theme.capture(host, window, original = false)
        theme.prepare(body)
        ReflectionHelpers.setField(parent, "selectedPreparation", reference to app.smallthings.email.legacy.activity.SelectedReaderPreparation())
        ReflectionHelpers.setField(parent, "selectedDecodeOwner", selection)
        ReflectionHelpers.setField(parent, "selectedTheme", theme)
        assertFalse(reader.isResumed)
        assertFalse(neighbor.isResumed)
        assertNull(parent.takeSelectedTheme(neighbor, body, window, account))
        assertNull(parent.takeSelectedTheme(reader, body, android.os.Binder(), account))
        assertNull(parent.takeSelectedTheme(reader, decodedBody(), window, account))
        assertSame(body.text, checkNotNull(parent.takeSelectedTheme(reader, body, window, account)).source)
        assertNull(parent.takeSelectedTheme(reader, body, window, account))
    }

    @Test
    fun bindingBeforeResumeOffersOnlyItsDecodedInfoForPureProjection() = exercise {
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        val info = decodedBody(html = "<p>Selected offline body</p>")
        var offered: MessageViewInfo? = null
        top.isSelectedReader = { false }
        top.takeSelectedTheme = { supplied -> offered = supplied; null }
        callbacks.onMessageViewInfoLoadFinished(info)
        assertSame(info, offered)
        assertFalse(reader.bodyPresented)
        verify(currentBodyRenderer(), never()).showPictures()
    }

    @Test
    fun replacedContainerAndChangedUrlCannotUncoverRetainedReader() = exercise {
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        top.presentPendingBody()
        callbacks.onMessageViewInfoLoadFinished(decodedBody())
        val cover = top.findViewById<View>(R.id.reader_pending_body_cover)
        val oldCompletion = captureCompletion(webView, "<p>Body</p>")
        val replacement = "<p>Replacement</p>"
        top.showMessage(account, decodedBody(html = replacement))
        oldCompletion.onFinished(null)
        assertTrue(cover.isShown)
        val current = currentBodyRenderer()
        val completion = captureCompletion(current, replacement)
        deselect()
        completion.onFinished(null)
        assertEquals("A retained page can catch up before reselection", View.GONE, cover.visibility)
        assertFalse(reader.bodyPresented)
    }

    @Test
    @Config(sdk = [28, 35], shadows = [DelayedViewportFence::class])
    fun terminalSelectedNavigationOffersRetryAndOnlyTheRecoveredFenceUncoversTheBody() = withRenderedReader {
        val renderer = top.findViewById<NativeMessageBodyView>(R.id.message_content)
        val original = checkNotNull(renderer.submission())
        val cover = top.findViewById<View>(R.id.reader_pending_body_cover)
        val failedBody = renderer.parent as MessageContainerView
        val header = top.messageHeaderView
        val subject = header.findViewById<TextView>(R.id.subject)
        val originalSubject = subject.text.toString()
        assertTrue(header.isShown && originalSubject.isNotBlank())
        assertTrue(cover.isShown)
        assertNull(top.findViewById<View>(R.id.reader_load_failure_retry))
        original.finish(IllegalStateException("Synthetic render failure"))
        advance(16)
        val retry = checkNotNull(top.findViewById<NativeXmlButton>(R.id.reader_load_failure_retry))
        val error = top.findViewById<NativeXmlTextView>(R.id.reader_load_failure_message)
        assertTrue(error.isShown)
        assertEquals(host.getString(R.string.status_loading_error), error.text.toString())
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, error.accessibilityLiveRegion)
        assertTrue(retry.isShown && retry.isEnabled)
        assertEquals(host.getString(R.string.message_list_retry), retry.text.toString())
        assertFalse(loadingIndicator()?.isShown == true)
        assertNull(failedBody.parent)
        assertFalse(failedBody.isAttachedToWindow)
        assertTrue(header.isShown)
        assertEquals(originalSubject, subject.text.toString())
        assertFalse(cover.isShown)
        clickRetry(retry)
        assertTrue(header.isShown && cover.isShown)
        assertEquals(originalSubject, subject.text.toString())
        callbacks.onMessageDataLoadFinished(localMessage)
        callbacks.onMessageViewInfoLoadFinished(decodedBody(html = "<p>Recovered body</p>"))
        val fresh = top.findViewById<NativeMessageBodyView>(R.id.message_content)
        val recovered = checkNotNull(fresh.submission())
        original.finish(IllegalStateException("Late failure"))
        assertTrue(cover.isShown)
        recovered.finish()
        advance(16)
        assertNull(top.findViewById<View>(R.id.reader_load_failure_retry))
        assertFalse(cover.isShown)
        assertTrue(header.isShown)
        assertEquals(originalSubject, subject.text.toString())
    }

    @Test
    @Config(sdk = [28, 35], shadows = [DelayedViewportFence::class])
    fun deferredTerminalErrorWaitsForReselectionWithoutACommit() = withRenderedReader {
        val renderer = top.findViewById<NativeMessageBodyView>(R.id.message_content)
        checkNotNull(renderer.submission()).finish(IllegalStateException("Synthetic render failure"))
        deselect()
        advance(16)
        assertNull(top.findViewById<View>(R.id.reader_load_failure_retry))
        reselectReader()
        advance(16)
        assertTrue(checkNotNull(top.findViewById<View>(R.id.reader_load_failure_retry)).isShown)
    }

    @Test
    @Config(sdk = [28, 35], shadows = [DelayedViewportFence::class])
    fun rebindingBeforeTerminalDeliveryKeepsTheReplacementDocument() = withRenderedReader {
        val renderer = top.findViewById<NativeMessageBodyView>(R.id.message_content)
        checkNotNull(renderer.submission()).finish(IllegalStateException("Synthetic render failure"))
        val replacement = decodedBody(html = "<p>New selection data</p>")
        callbacks.onMessageViewInfoLoadFinished(replacement)
        advance(16)
        assertSame(replacement, currentDecodedMessage())
        assertNull(top.findViewById<View>(R.id.reader_load_failure_retry))
        assertTrue(top.findViewById<View>(R.id.reader_pending_body_cover).isShown)
    }

    @Test
    @Config(sdk = [28, 35], shadows = [DelayedViewportFence::class])
    fun passiveMainFrameErrorCannotReplaceTheSelectedReader() = withRenderedReader {
        // Keep the selected container's failure hook installed while exercising passive dispatch.
        val passive = top.findViewById<NativeMessageBodyView>(R.id.message_content)
        var commits = 0
        passive.displayPreview("<html><head></head><body>Neighbor</body></html>") { commits++ }
        val preview = checkNotNull(passive.submission())
        preview.finish(IllegalStateException("Synthetic preview failure"))
        advance(16)
        assertNull(top.findViewById<View>(R.id.reader_load_failure_retry))
        assertTrue(top.findViewById<View>(R.id.reader_pending_body_cover).isShown)
        preview.finish()
        assertEquals(1, commits)
    }

    private fun withRenderedReader(check: Session.() -> Unit) = exercise(focusWindow = true) {
        org.mockito.Mockito.mockStatic(androidx.webkit.WebViewFeature::class.java).use {
            val config = app.smallthings.email.legacy.view.WebViewConfig(false, false, 100)
            loadKoinModules(module {
                single<WebViewConfigProvider> { mock { on { createForMessageView() }.thenReturn(config) } }
                single<app.smallthings.email.feature.mail.message.reader.api.css.CssVariableNameProvider> { mock() }
            })
            ReflectionHelpers.setField(top, "layoutInflater", LayoutInflater.from(host))
            bindOwnedFailureTestHeader()
            top.presentPendingBody()
            callbacks.onMessageViewInfoLoadFinished(decodedBody(html = "<html><head></head><body>Selected body</body></html>"))
            check()
        }
    }

    private fun captureCompletion(renderer: NativeMessageBodyView, html: String):
        org.smallthingz.blitz.MessageBodyView.RenderListener {
        val listener = argumentCaptor<org.smallthingz.blitz.MessageBodyView.RenderListener>()
        verify(renderer).display(eq(html), anyOrNull(), any(), any(), listener.capture())
        return listener.lastValue
    }

    @Test
    fun colorOverflowOffersBothDirectionsOnlyForTheCurrentSelectedBody() = exercise(focusWindow = true) {
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        callbacks.onMessageViewInfoLoadFinished(decodedBody())
        val popup = android.widget.PopupMenu(host, top)
        popup.inflate(R.menu.message_view_option_menu)
        val item = popup.menu.findItem(R.id.toggle_message_colors)
        fun prepare() = ReflectionHelpers.callInstanceMethod<Unit>(reader, "prepareColorMenu",
            ReflectionHelpers.ClassParameter.from(android.view.Menu::class.java, popup.menu))
        fun activate() = popup.menu.performIdentifierAction(R.id.toggle_message_colors, 0)
        prepare()
        assertFalse(item.isVisible)
        captureCompletion(currentBodyRenderer(), "<p>Body</p>").onFinished(null)
        prepare()
        assertTrue(item.isVisible)
        assertEquals(host.getString(R.string.reader_show_original_colors), item.title.toString())
        assertNotNull(item.icon)
        assertTrue(activate())
        assertTrue(top.originalColors)
        val next = argumentCaptor<org.smallthingz.blitz.MessageBodyView.RenderListener>()
        verify(currentBodyRenderer(), times(2)).display(eq("<p>Body</p>"), anyOrNull(), any(), any(), next.capture())
        next.lastValue.onFinished(null)
        prepare()
        assertTrue(item.isVisible)
        assertEquals(host.getString(R.string.reader_match_app_theme), item.title.toString())
        top.isSelectedReader = { false }
        assertFalse(activate())
        top.isSelectedReader = { true }
        assertTrue(activate())
        assertFalse(top.originalColors)
        val replacement = "<p>Rebound selected body</p>"
        callbacks.onMessageViewInfoLoadFinished(decodedBody(html = replacement))
        captureCompletion(currentBodyRenderer(), replacement).onFinished(null)
        prepare()
        assertFalse(item.isVisible)
        assertFalse(activate())
        val fresh = PopupMenu(host, top).apply { inflate(R.menu.message_view_option_menu) }.menu
        ReflectionHelpers.callInstanceMethod<Unit>(reader, "prepareColorMenu",
            ReflectionHelpers.ClassParameter.from(android.view.Menu::class.java, fresh))
        assertTrue(fresh.findItem(R.id.toggle_message_colors).isVisible)
        assertTrue(fresh.performIdentifierAction(R.id.toggle_message_colors, 0))
        assertTrue(top.originalColors)
    }

    @Test
    fun readerHeaderOnlyWritesChangedSubjectText() = exercise {
        val header = top.findViewById<MessageHeader>(R.id.header_container)
        val subject = header.findViewById<TextView>(R.id.subject)
        val envelope = "Synthetic outer subject"
        header.setSubject(envelope)
        var writes = 0
        subject.doAfterTextChanged { writes++ }

        val decoded = String(envelope.toCharArray())
        assertNotSame(envelope, decoded)
        header.setSubject(decoded)
        assertEquals(0, writes)
        assertEquals(envelope, subject.text.toString())

        val protectedSubject = "Synthetic protected subject"
        header.setSubject(protectedSubject)
        assertEquals(1, writes)
        assertEquals(protectedSubject, subject.text.toString())

        header.context.setTheme(ThemeR.style.Theme2_Main_Dark)
        header.dispatchConfigurationChanged(Configuration(header.resources.configuration))
        val writesAfterRebind = writes
        header.setSubject(String(protectedSubject.toCharArray()))
        assertEquals(writesAfterRebind, writes)
        assertEquals(protectedSubject, subject.text.toString())

        val noSubject = host.getString(R.string.general_no_subject)
        header.setSubject(noSubject)
        header.setSubject(String(noSubject.toCharArray()))
        assertEquals(writesAfterRebind + 1, writes)
        assertEquals(noSubject, subject.text.toString())
    }

    @Test
    fun pendingFullscreenToSplitRestoresDecodedParticipantDetails() = exercise {
        assertDecodedParticipantDetailsAfterModeChange(initialFullscreen = true)
    }

    @Test
    fun pendingSplitToFullscreenKeepsDecodedParticipantDetailsOnToolbar() = exercise {
        assertDecodedParticipantDetailsAfterModeChange(initialFullscreen = false)
    }

    private fun Session.assertDecodedParticipantDetailsAfterModeChange(initialFullscreen: Boolean) {
        val header = top.findViewById<MessageHeader>(R.id.header_container)
        top.messageHeaderView = header
        top.isSelectedReader = { false }
        val participants = header.findViewById<View>(R.id.participants_container)
        val readerHost = mock<MessageHomeActivity>()
        var fullscreen = initialFullscreen
        whenever(readerHost.usesFullscreenReaderToolbar()).thenAnswer { fullscreen }
        val page = spy(reader)
        doReturn(top).whenever(page).view
        doReturn(readerHost).whenever(page).activity
        fun presentIndex(title: String) {
            val row = mock<MessageListItem> {
                on { messageReference }.thenReturn(reference)
                on { account }.thenReturn(this@assertDecodedParticipantDetailsAfterModeChange.account)
                on { subject }.thenReturn(title)
                on { displayName }.thenReturn("Indexed author")
                on { uniqueId }.thenReturn(19L)
                on { databaseId }.thenReturn(319L)
                on { threadCount }.thenReturn(1)
            }
            page.refreshLoadingHeader(MessageListInfo(listOf(row), false, false, false, false))
            assertEquals(title, header.findViewById<TextView>(R.id.subject).text.toString())
            assertFalse(participants.isEnabled)
            assertFalse(participants.isClickable)
            assertFalse(participants.isFocusable)
        }
        presentIndex("Initial index")
        fullscreen = !initialFullscreen
        presentIndex("Updated index")

        val listener = mock<MessageHeaderClickListener>()
        header.setMessageHeaderClickListener(listener)
        whenever(localMessage.from).thenReturn(arrayOf(Address("settled-author@example.invalid")))
        whenever(localMessage.getRecipients(any())).thenReturn(emptyArray())
        whenever(localMessage.replyTo).thenReturn(emptyArray())
        whenever(localMessage.getHeader(any())).thenReturn(emptyArray())
        ReflectionHelpers.setField(page, "account", account)
        ReflectionHelpers.callInstanceMethod<Unit>(page, "displayHeaderForLoadingMessage",
            ReflectionHelpers.ClassParameter.from(LocalMessage::class.java, localMessage))
        assertTrue(participants.isEnabled)
        assertEquals(!fullscreen, participants.isClickable)
        assertEquals(!fullscreen, participants.isFocusable)
        if (!fullscreen) {
            assertTrue(participants.performClick())
            verify(listener).onParticipantsContainerClick()
        }
    }

    @Test
    fun arabicRecipientFirstMeasureUsesItsLocalizedTextAndSettlesAtFullHeight() = exercise {
        val config = Configuration(host.resources.configuration).apply {
            fontScale = 2f
            setLocale(Locale.forLanguageTag("ar"))
        }
        val context = ContextThemeWrapper(host.createConfigurationContext(config), ThemeR.style.Theme2_Main_Dark)
        val header = LayoutInflater.from(context).inflate(R.layout.message_view_header, null) as MessageHeader
        val row = header.findViewById<RecipientNamesView>(R.id.recipients)
        val name = row.findViewById<TextView>(R.id.recipient_names)
        row.layoutDirection = View.LAYOUT_DIRECTION_RTL
        row.setRecipients(listOf("فريق الدعم"), 1)
        val width = View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY)
        val natural = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        row.measure(width, natural)
        val first = row.measuredHeight
        assertEquals("The recipient row must measure the actual localized glyphs on its first pass",
            context.getString(R.string.message_view_recipients_format, "فريق الدعم"), name.text.toString())
        row.layout(0, 0, row.measuredWidth, first)
        assertEquals(name.measuredHeight, name.height)
        assertTrue(first >= name.height)
        row.forceLayout()
        row.measure(width, natural)
        assertEquals(first, row.measuredHeight)
    }

    @Test
    fun completeAndPartialRebindsMeasureOnlyTheRemainderTheReaderNeeds() = exercise {
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        top.isSelectedReader = { true }
        val phases = mutableListOf<String>()
        ReaderOpenQaTrace.observeForQa { _, phase, _, _, _ -> phases += phase }
        fun bind(incomplete: Boolean): Int {
            callbacks.onMessageViewInfoLoadFinished(decodedBody(incomplete = incomplete))
            top.setCompactActions(true)
            ReaderOpenQaTrace.setSelectionForQa(Any())
            top.traceFirstGeometry(checkNotNull(ReaderOpenQaTrace.takeSelection()), { true }, { true })
            phases.clear()
            top.forceLayout()
            top.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
            top.layout(0, 0, top.measuredWidth, top.measuredHeight)
            assertTrue("Measured the selected compact page", "selected-first-measure-complete" in phases)
            assertFalse("Decoded remainder geometry must never inflate a second button", "reader-detached-remainder-probe-start" in phases)
            val button = top.findViewById<View>(R.id.download_remainder)
            assertEquals(incomplete, button?.visibility == View.VISIBLE)
            val reply = checkNotNull(top.findViewById<View>(R.id.reader_footer_reply))
            assertTrue(reply.isShown)
            return top.findViewById<View>(R.id.message_scrollview).height
        }
        try {
            val full = bind(false)
            assertNull(top.findViewById<View>(R.id.download_remainder))
            val partial = bind(true)
            assertTrue("Partial download reserves space for its mounted command", partial < full)
            assertEquals(full, bind(false))
            assertEquals(partial, bind(true))
        } finally {
            ReaderOpenQaTrace.observeForQa(null)
        }
    }

    @Test fun compactMeasurementUsesTheLiveXmlCoverAcrossBodyReplacement() = exercise {
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        val cover = top.findViewById<TextView>(R.id.reader_pending_body_cover)
        val oldLeading = cover.lineHeight
        val frame = top.findViewById<FrameLayout>(R.id.message_container)
        val viewport = top.findViewById<View>(R.id.message_scrollview)
        val materialized = mutableListOf<MessageContainerView>()
        val lookupCounts = mutableListOf<Int>()
        fun layoutPage() {
            top.forceLayout()
            top.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY))
            top.layout(0, 0, top.measuredWidth, top.measuredHeight)
        }
        for (incomplete in listOf(true, false)) {
            callbacks.onMessageViewInfoLoadFinished(decodedBody(incomplete = incomplete))
            top.setCompactActions(true)
            val mounted = frame.getChildAt(0) as MessageContainerView
            assertTrue(mounted.isAttachedToWindow && mounted !in materialized)
            materialized += mounted
            val leaf = spy(TextView(host).apply { text = "Mounted fixture body" })
            mounted.addView(leaf)
            fun coverSearches(): Int = org.mockito.Mockito.mockingDetails(leaf).invocations.count {
                it.method.name == "findViewById" && it.arguments.singleOrNull() == R.id.reader_pending_body_cover
            }
            val initialSearches = coverSearches()
            assertNull(mounted.findViewById<View>(R.id.reader_pending_body_cover))
            assertEquals(initialSearches + 1, coverSearches())

            top.retirePendingBody()
            val accessibility = animator.importantForAccessibility
            val focus = animator.descendantFocusability
            val start = coverSearches()
            top.presentPendingBody()
            assertEquals(View.VISIBLE, cover.visibility)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, animator.importantForAccessibility)
            assertEquals(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS, animator.descendantFocusability)
            top.retirePendingBody()
            assertEquals(View.GONE, cover.visibility)
            assertEquals(accessibility, animator.importantForAccessibility)
            assertEquals(focus, animator.descendantFocusability)
            cover.setLineHeight(oldLeading)
            layoutPage()
            val originalViewportHeight = viewport.height
            assertTrue(top.findViewById<View>(R.id.reader_footer_forward)?.isShown == true)
            cover.setLineHeight(1800)
            layoutPage()
            assertTrue(top.findViewById<View>(R.id.reader_footer_forward)?.isShown != true)
            cover.setLineHeight(oldLeading)
            layoutPage()
            assertEquals(originalViewportHeight, viewport.height)
            assertTrue(top.findViewById<View>(R.id.reader_footer_forward)?.isShown == true)
            lookupCounts += coverSearches() - start
        }
        assertFalse(materialized.first().isAttachedToWindow)
        assertEquals(listOf(0, 0), lookupCounts)
    }

    @Test
    fun compactFooterKeepsLocalizedTargetsAndViewportAcrossImagePolicy() = exercise {
        for ((scale, language, paneWidth) in listOf(Triple(1f, "en", 360), Triple(2f, "ar", 240))) {
            val config = Configuration(host.resources.configuration).apply {
                fontScale = scale
                setLocale(Locale.forLanguageTag(language))
            }
            val themed = ContextThemeWrapper(host.createConfigurationContext(config), ThemeR.style.Theme2_Main_Dark)
            val frame = LayoutInflater.from(themed).inflate(R.layout.message, null) as MessageTopView
            val header = frame.findViewById<MessageHeader>(R.id.header_container)
            populateConsentFixtureHeader(header, language == "ar")
            header.setSenderInToolbar(true)
            header.visibility = View.VISIBLE
            header.setSubject("A long fixture subject with multiple lines of text to consume the full collapsed title allowance")
            frame.setCompactActions(true)
            val heightDp = if (scale > 1f) 760 else 540
            val remainder = frame.findViewById<ViewStub>(R.id.reader_download_remainder_stub).inflate()
            frame.layoutDirection = config.layoutDirection
            host.setContentView(frame)
            fun dp(value: Int) = (value * themed.resources.displayMetrics.density).roundToInt()
            fun rect(view: View): android.graphics.Rect {
                val bounds = android.graphics.Rect(0, 0, view.width, view.height)
                frame.offsetDescendantRectToMyCoords(view, bounds)
                return bounds
            }
            for (download in listOf(false, true)) {
                remainder.visibility = if (download) View.VISIBLE else View.GONE
                var expected: List<android.graphics.Rect>? = null
                for (blocked in listOf(false, true, false)) {
                    frame.presentPendingImageConsent(blocked, ShowPictures.NEVER)
                    frame.measure(View.MeasureSpec.makeMeasureSpec(dp(paneWidth), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(dp(heightDp), View.MeasureSpec.EXACTLY))
                    frame.layout(0, 0, frame.measuredWidth, frame.measuredHeight)
                    val reply = frame.findViewById<NativeXmlButton>(R.id.reader_footer_reply)
                    val forward = frame.findViewById<NativeXmlButton>(R.id.reader_footer_forward)
                    val images = frame.findViewById<NativeXmlButton>(R.id.reader_footer_images)
                    val group = frame.getChildAt(frame.indexOfChild(frame.findViewById<View>(R.id.message_scrollview)) + 1)
                    val secondary = if (blocked) images else forward
                    val hidden = if (blocked) forward else images
                    val controls = listOf(reply, secondary)
                    for (button in controls) {
                        assertTrue(button.isShown)
                        assertFalse(button.isEnabled)
                        assertTrue(button.width >= dp(48) && button.height >= dp(48))
                        assertTrue("Full intrinsic button height required", button.height >= button.intrinsicHeight(button.width))
                        val paragraph = checkNotNull(button.label.currentParagraph)
                        assertFalse("Complete localized label required", paragraph.didExceedMaxLines)
                        assertTrue(rect(group).contains(rect(button)))
                    }
                    assertFalse(hidden.isShown)
                    assertFalse(hidden.isClickable)
                    assertFalse(android.graphics.Rect.intersects(rect(reply), rect(secondary)))
                    val viewport = rect(frame.findViewById(R.id.message_scrollview))
                    val bodyStart = rect(frame.findViewById(R.id.reader_body_slot)).top
                    val minBody = maxOf(dp(48), 3 * frame.findViewById<TextView>(R.id.reader_pending_body_cover).lineHeight)
                    assertTrue("Initial body area must remain usable", viewport.bottom - bodyStart >= minBody)
                    assertTrue(viewport.bottom <= rect(group).top)
                    if (download) {
                        assertTrue(remainder.isShown)
                        assertTrue(rect(group).bottom <= rect(remainder).top)
                        assertTrue(rect(remainder).bottom <= frame.height)
                    }
                    val current = listOf(rect(header), rect(frame.findViewById(R.id.reader_body_slot)), viewport,
                        rect(group), rect(reply), rect(secondary))
                    val components = listOf(R.id.subject, R.id.participants_container, R.id.recipients,
                        R.id.recipient_names, R.id.date, R.id.reader_header_footer).joinToString { id ->
                        val child = frame.findViewById<View>(id)
                        "${themed.resources.getResourceEntryName(id)}=${rect(child)}/${child.measuredHeight}"
                    }
                    println("Reader header scale=$scale locale=$language blocked=$blocked remainder=$download $components")
                    expected?.let { assertEquals(it, current) }
                    expected = current
                    if (blocked) {
                        frame.setCompactActions(false)
                        frame.measure(View.MeasureSpec.makeMeasureSpec(dp(paneWidth), View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(dp(heightDp), View.MeasureSpec.EXACTLY))
                        frame.layout(0, 0, frame.measuredWidth, frame.measuredHeight)
                        val without = rect(frame.findViewById(R.id.message_scrollview)).height()
                        println("Reader viewport widthDp=$paneWidth scale=$scale locale=$language remainder=$download " +
                            "withStripPx=${viewport.height()} withoutStripPx=$without costPx=${without - viewport.height()}")
                        assertTrue(without > viewport.height())
                        frame.setCompactActions(true)
                    }
                }
            }
            if (scale == 2f) {
                frame.presentPendingImageConsent(true, ShowPictures.NEVER)
                frame.measure(View.MeasureSpec.makeMeasureSpec(dp(480), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(dp(112), View.MeasureSpec.EXACTLY))
                frame.layout(0, 0, frame.measuredWidth, frame.measuredHeight)
                assertNull(frame.findViewById<View>(R.id.reader_footer_images))
                assertTrue(frame.findViewById<View>(R.id.message_scrollview).height > 0)
                assertTrue(remainder.isShown && rect(remainder).bottom <= frame.height)
                assertNull(frame.imageConsentMenuOwner())
            }
        }
    }

    @Test
    fun compactFooterRetiresRemoteImageNodesAndKeepsShortPaneMenuOwnedByItsBody() = exercise {
        val accounts = org.koin.core.context.GlobalContext.get().get<LegacyAccountManager>()
        val flushAccount = queueFooterAccountLookup()
        var selected = true
        top.isSelectedReader = { selected }
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        // The test Host has no fullscreen toolbar. Apply compact placement after its real header callback.
        top.setCompactActions(true)
        top.resumeReaderPresentation()
        fun measure(height: Int): Int {
            top.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            top.layout(0, 0, 360, height)
            return top.findViewById<View>(R.id.message_scrollview).height
        }
        fun blocked(index: Int): NativeXmlButton {
            val html = "<img src='https://fixture.invalid/$index.png'>"
            top.presentPendingImageConsent(true, ShowPictures.NEVER)
            measure(640)
            val pending = top.findViewById<NativeXmlButton>(R.id.reader_footer_images)
            assertFalse(pending.isEnabled)
            val before = top.findViewById<View>(R.id.message_scrollview).height
            callbacks.onMessageViewInfoLoadFinished(decodedBody(html = html))
            assertEquals(before, measure(640))
            return top.findViewById<NativeXmlButton>(R.id.reader_footer_images).also {
                assertTrue("The exact selected decoded body admits consent before its visual fence", it.isShown && it.isEnabled)
                assertFalse(pending.isAttachedToWindow)
            }
        }
        val first = blocked(1)
        val firstRenderer = currentBodyRenderer()
        val second = blocked(2)
        val secondRenderer = currentBodyRenderer()
        first.performClick()
        verify(firstRenderer, never()).showPictures()
        flushAccount()
        verify(secondRenderer, never()).showPictures()
        selected = false
        second.performClick()
        selected = true
        whenever(accounts.findById(account.id)).thenReturn(null)
        second.performClick()
        flushAccount()
        verify(secondRenderer, never()).showPictures()
        whenever(accounts.findById(account.id)).thenReturn(account)
        assertNull(top.imageConsentMenuOwner())
        assertTrue(measure(64) > 0)
        assertNull(top.findViewById<View>(R.id.reader_footer_images))
        val page = spy(reader)
        val home = mock<MessageHomeActivity>()
        whenever(home.usesFullscreenReaderToolbar()).thenReturn(true)
        doReturn(home).whenever(page).activity
        val menu = PopupMenu(host, top).apply { inflate(R.menu.message_view_option_menu) }.menu
        fun prepare() = ReflectionHelpers.callInstanceMethod<Unit>(page, "prepareCompactImageMenu",
            ReflectionHelpers.ClassParameter.from(Menu::class.java, menu))
        fun consentItem() = (0 until menu.size()).map(menu::getItem).single {
            it.isVisible && it.title == host.getString(R.string.message_view_show_remote_images_action)
        }
        prepare()
        val staleMenuItem = consentItem()
        callbacks.onMessageViewInfoLoadFinished(decodedBody(html = "<img src='https://fixture.invalid/third.png'>"))
        measure(64)
        prepare()
        val currentItem = consentItem()
        assertFalse(staleMenuItem === currentItem)
        assertFalse(menu.performIdentifierAction(staleMenuItem.itemId, 0))
        second.performClick()
        flushAccount()
        verify(secondRenderer, never()).showPictures()
        val third = currentBodyRenderer()
        verify(third, never()).showPictures()
        assertTrue(menu.performIdentifierAction(currentItem.itemId, 0))
        flushAccount()
        verify(third).showPictures()
        // Consent is per message; reset it with a separate Session for the tall route.
        assertNull(top.imageConsentMenuOwner())
    }

    @Test
    fun tallCompactFooterAdmitsConsentOnlyOnceBeforeFirstVisualFence() = exercise {
        val flushAccount = queueFooterAccountLookup()
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        // The test Host has no fullscreen toolbar. Apply compact placement after its real header callback.
        top.setCompactActions(true)
        top.resumeReaderPresentation()
        callbacks.onMessageViewInfoLoadFinished(decodedBody(html = "<img src='https://fixture.invalid/current.png'>"))
        top.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        top.layout(0, 0, 360, 720)
        assertNull(top.imageConsentMenuOwner())
        val active = top.findViewById<NativeXmlButton>(R.id.reader_footer_images)
        active.performClick()
        active.performClick()
        flushAccount()
        verify(currentBodyRenderer()).showPictures()
        assertFalse(active.isAttachedToWindow)
        assertTrue(top.findViewById<NativeXmlButton>(R.id.reader_footer_forward).isEnabled)
    }

    @Test
    fun compactFooterDispatchesExistingReplyAndForwardOnlyForSelectedDecodedMessage() = exercise {
        val flushAccount = queueFooterAccountLookup()
        startReader()
        whenever(localMessage.from).thenReturn(arrayOf(Address("author@example.invalid")))
        whenever(localMessage.getRecipients(any())).thenReturn(emptyArray())
        whenever(localMessage.replyTo).thenReturn(emptyArray())
        whenever(localMessage.getHeader(any())).thenReturn(emptyArray())
        whenever(localMessage.makeMessageReference()).thenReturn(reference)
        callbacks.onMessageDataLoadFinished(localMessage)
        val html = "<p>Authoritative body</p>"
        val info = decodedBody(html = html)
        callbacks.onMessageViewInfoLoadFinished(info)
        val page = spy(reader)
        val home = mock<MessageHomeActivity>()
        whenever(home.usesFullscreenReaderToolbar()).thenReturn(true)
        doReturn(home).whenever(page).activity
        doReturn(top).whenever(page).view
        val listener = mock<MessageViewFragment.MessageViewFragmentListener>()
        ReflectionHelpers.setField(page, "fragmentListener", listener)
        ReflectionHelpers.callInstanceMethod<Unit>(page, "initializeMessageTopView",
            ReflectionHelpers.ClassParameter.from(MessageTopView::class.java, top))
        var selected = true
        val pane = mock<MessageViewContainerFragment>()
        doReturn(pane).whenever(page).parentFragment
        whenever(pane.ownsReaderAction(page)).thenAnswer {
            selected && top.isAttachedToWindow && top.isShown
        }
        top.isSelectedReader = { selected }
        whenever(top.messageHeaderView.readerReplyActions()).thenReturn(
            listOf(app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction.REPLY))
        top.resumeReaderPresentation()
        top.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
        top.layout(0, 0, 360, 640)
        val reply = top.findViewById<NativeXmlButton>(R.id.reader_footer_reply)
        val forward = top.findViewById<NativeXmlButton>(R.id.reader_footer_forward)
        assertTrue(reply.isEnabled && forward.isEnabled)
        selected = false
        reply.performClick()
        forward.performClick()
        verifyNoInteractions(listener)
        selected = true
        reply.performClick()
        forward.performClick()
        flushAccount()
        verify(listener).onReply(eq(reference), anyOrNull())
        verify(listener).onForward(eq(reference), anyOrNull())
        ReflectionHelpers.setField(page, "mMessageViewInfo", decodedBody())
        forward.performClick()
        flushAccount()
        verify(listener, times(1)).onForward(eq(reference), anyOrNull())
        top.setCompactActions(false)
        assertFalse(reply.isAttachedToWindow)
        assertFalse(forward.isAttachedToWindow)
    }

    @Test
    @Config(sdk = [28, 35])
    fun attachedHeaderOwnsParticipantChromeAndPreservesActionPadding() = exercise {
        val parent = LinearLayout(host)
        host.setContentView(parent)
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            val header = LayoutInflater.from(top.context).inflate(R.layout.message_view_header, parent, false) as MessageHeader
            header.layoutDirection = direction
            val participants = header.findViewById<View>(R.id.participants_container)
            val reply = header.findViewById<View>(R.id.menu_primary_action)
            val overflow = header.findViewById<View>(R.id.menu_overflow)
            assertNull(participants.foreground)
            assertNull(reply.background)
            assertNull(overflow.background)
            parent.addView(header)
            advance(32)
            fun dp(value: Int) = (value * header.resources.displayMetrics.density).roundToInt()
            for (fullscreen in listOf(false, true, false)) {
                header.setSenderInToolbar(fullscreen)
                assertTrue(participants.foreground?.isStateful == true)
                assertTrue(reply.background?.isStateful == true)
                assertTrue(overflow.background?.isStateful == true)
                assertEquals(dp(12), reply.paddingStart)
                assertEquals(dp(12), reply.paddingEnd)
                assertEquals(dp(14), overflow.paddingStart)
                assertEquals(dp(10), overflow.paddingEnd)
                assertEquals(if (fullscreen) View.GONE else View.VISIBLE, overflow.visibility)
            }
            parent.removeView(header)
        }
    }

    @Test
    @Config(sdk = [28, 35])
    fun fullscreenHeaderBindsPaneFeedbackWhenActionsBecomeAvailable() = exercise {
        val parent = FrameLayout(host)
        host.setContentView(parent)
        val themed = ContextThemeWrapper(host, ThemeR.style.Theme2_Main_Dark)
        val header = LayoutInflater.from(themed).inflate(R.layout.message_view_header, parent, false) as MessageHeader
        val participants = header.findViewById<View>(R.id.participants_container)
        val reply = header.findViewById<ImageView>(R.id.menu_primary_action)
        val overflow = header.findViewById<ImageView>(R.id.menu_overflow)
        header.setSenderInToolbar(true)
        parent.addView(header)
        assertTrue(header.isAttachedToWindow)
        assertTrue(header.findViewById<View>(R.id.subject).background?.isStateful == true)
        assertTrue(header.findViewById<View>(R.id.flagged).background?.isStateful == true)
        assertNull(participants.foreground)
        assertNull(reply.background)
        assertNull(overflow.background)

        fun assertPaneFeedback() {
            assertTrue(participants.isClickable && participants.isFocusable)
            assertTrue(participants.foreground?.isStateful == true)
            assertTrue(reply.background?.isStateful == true)
            assertTrue(overflow.isShown && overflow.background?.isStateful == true)
            val ink = header.context.reverbUiEnvironment().colors.ink
            assertEquals(PorterDuffColorFilter(ink, PorterDuff.Mode.SRC_ATOP), overflow.colorFilter)
        }
        header.setSenderInToolbar(false)
        assertPaneFeedback()
        val darkInk = header.context.reverbUiEnvironment().colors.ink
        val dark = overflow.background
        header.setSenderInToolbar(true)
        header.setSenderInToolbar(false)
        assertSame(dark, overflow.background)

        header.setSenderInToolbar(true)
        header.context.setTheme(ThemeR.style.Theme2_Main_Light)
        header.dispatchConfigurationChanged(header.resources.configuration)
        assertTrue(darkInk != header.context.reverbUiEnvironment().colors.ink)
        assertSame(dark, overflow.background)
        header.setSenderInToolbar(false)
        assertNotSame(dark, overflow.background)
        assertPaneFeedback()
    }

    @Test
    fun retainedFullscreenPagesShowActualRecipientsBeforeAndAfterToolbarOwnership() = exercise {
        val first = top.findViewById<MessageHeader>(R.id.header_container)
        val content = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        (first.parent as ViewGroup).removeView(first)
        val second = LayoutInflater.from(first.context).inflate(R.layout.message_view_header, content, false) as MessageHeader
        val toolbar = NativeMailToolbar(first.context)
        content.addView(toolbar)
        content.addView(first)
        content.addView(second)
        host.setContentView(content)
        advance(32)

        fun envelope(sender: String, recipient: String): MimeMessage {
            val raw = listOf(
                "From: $sender", "To: $recipient", "Date: Tue, 1 Jan 2030 11:00:00 +0000",
                "Subject: Synthetic reader metadata", "", "Fixture body",
            ).joinToString("\r\n")
            return MimeMessage.parseMimeMessage(raw.byteInputStream(), false)
        }

        val firstFrom = "first@example.invalid"
        val secondFrom = "second@example.invalid"
        val firstTo = "inbox-list@example.invalid"
        val secondTo = "recipient@example.invalid"
        fun setup(header: MessageHeader, sender: String, recipient: String): View {
            header.setSenderInToolbar(true)
            header.populate(envelope(sender, recipient), account, false, false)
            return header.senderHeading()
        }
        val a = setup(first, firstFrom, firstTo)
        val b = setup(second, secondFrom, secondTo)
        fun pageGeometry(page: MessageHeader): List<Int> {
            page.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            page.layout(0, 0, page.measuredWidth, page.measuredHeight)
            val subject = page.findViewById<View>(R.id.subject)
            val participants = page.findViewById<View>(R.id.participants_container)
            val recipients = page.findViewById<View>(R.id.recipients)
            val date = page.findViewById<View>(R.id.date)
            return listOf(subject.left, subject.top, subject.width, subject.height, participants.top, participants.height,
                recipients.left, recipients.top, recipients.width, recipients.height, date.left, date.top, page.height)
        }
        val retainedFirstGeometry = pageGeometry(first)
        val retainedSecondGeometry = pageGeometry(second)
        fun expect(active: View, inactive: View, sender: String) {
            assertEquals(retainedFirstGeometry, pageGeometry(first))
            assertEquals(retainedSecondGeometry, pageGeometry(second))
            assertTrue(active.isAttachedToWindow)
            assertFalse(inactive.isAttachedToWindow)
            assertEquals(sender, (active as ReaderSenderHeading).address.text.toString())
            assertEquals("${host.getString(R.string.message_details_from_section_title)}, $sender", active.contentDescription.toString())
            for ((page, address) in listOf(first to firstTo, second to secondTo)) {
                val participants = page.findViewById<View>(R.id.participants_container)
                val recipients = page.findViewById<TextView>(R.id.recipient_names)
                val replyTo = page.context.getString(R.string.message_view_recipients_format, address)
                assertTrue("The held and selected pages both show their actual recipient label", recipients.isShown)
                assertEquals(replyTo, recipients.text.toString())
                val node = checkNotNull(recipients.createAccessibilityNodeInfo())
                assertTrue(node.isVisibleToUser)
                assertEquals(replyTo, node.text.toString())
                assertEquals(View.GONE, page.findViewById<View>(R.id.from).visibility)
                assertFalse(participants.isClickable)
                assertFalse(participants.isFocusable)
                assertEquals(View.GONE, page.findViewById<View>(R.id.menu_primary_action).visibility)
                assertEquals(View.GONE, page.findViewById<View>(R.id.menu_overflow).visibility)
            }
        }

        toolbar.setHeadingView(a)
        expect(a, b, firstFrom)
        toolbar.setHeadingView(b)
        toolbar.clearHeadingView(a) // A late pause from the previous page cannot dislodge the new owner.
        expect(b, a, secondFrom)
        toolbar.setHeadingView(a)
        expect(a, b, firstFrom)
        toolbar.clearHeadingView(a)
        for (page in listOf(first, second)) {
            val participants = page.findViewById<View>(R.id.participants_container)
            assertEquals(View.GONE, page.findViewById<View>(R.id.from).visibility)
            assertFalse(participants.isClickable)
            assertFalse(participants.isFocusable)
            page.setSenderInToolbar(false)
            assertTrue(participants.isClickable)
            assertTrue(participants.isFocusable)
            assertEquals(View.VISIBLE, page.findViewById<View>(R.id.from).visibility)
        }
    }

    @Test
    fun compactDecodedBlockedMessageExposesVisibleShowImagesWithoutOpeningOverflow() = exercise {
        val page = spy(reader)
        val owner = mock<MessageHomeActivity>()
        whenever(owner.usesFullscreenReaderToolbar()).thenReturn(true)
        doReturn(owner).whenever(page).activity
        doReturn(top).whenever(page).view
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        callbacks.onMessageViewInfoLoadFinished(decodedBody(html = "<img src='https://fixture.invalid/blocked.png'>"))
        top.messageHeaderView = top.findViewById(R.id.header_container)
        top.messageHeaderView.visibility = View.VISIBLE
        ReflectionHelpers.callInstanceMethod<Unit>(page, "bindSenderHeading")
        top.resumeReaderPresentation()
        top.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
        top.layout(0, 0, 360, 540)
        val label = host.getString(R.string.message_view_show_remote_images_action)
        fun hasAction(view: View): Boolean {
            if (view is NativeXmlButton && view.isShown && view.isEnabled && view.isClickable &&
                view.text.toString() == label) return true
            return view is ViewGroup && (0 until view.childCount).any { hasAction(view.getChildAt(it)) }
        }
        assertTrue("Blocked compact reader must expose its labeled image action without opening a menu", hasAction(top))
        verify(currentBodyRenderer(), never()).showPictures()
    }

    @Test
    fun fullscreenMetadataKeepsOutgoingSelfAndAliasRecipientFormatting() = exercise {
        val header = top.findViewById<MessageHeader>(R.id.header_container)
        (header.parent as ViewGroup).removeView(header)
        val toolbar = NativeMailToolbar(header.context)
        val content = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            addView(toolbar)
            addView(header)
        }
        host.setContentView(content)
        advance(32)
        header.setSenderInToolbar(true)
        val recipient = header.findViewById<TextView>(R.id.recipient_names)
        val primary = Identity(email = "owner@example.invalid", description = "Primary mailbox")
        val alias = Identity(email = "alias@example.invalid", description = "Archive alias")
        val singleIdentity = account.copy(identities = listOf(primary))

        data class Case(val headers: List<String>, val owner: LegacyAccount, val firstRecipient: String)
        val cases = listOf(
            Case(listOf("To: outside@example.invalid"), singleIdentity, "outside@example.invalid"),
            Case(listOf("To: owner@example.invalid"), singleIdentity,
                header.context.getString(R.string.message_view_to_me_text)),
            Case(listOf("To: delivery@example.invalid", "Cc: copied@example.invalid", "Bcc: alias@example.invalid"),
                account.copy(identities = listOf(primary, alias)), "Archive alias"),
        )
        fun measureHeader() {
            header.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            header.layout(0, 0, header.measuredWidth, header.measuredHeight)
        }
        for ((headers, owner, firstRecipient) in cases) {
            val raw = (listOf("From: owner@example.invalid") + headers +
                listOf("Date: Tue, 1 Jan 2030 11:00:00 +0000", "", "Fixture body")).joinToString("\r\n")
            header.populate(MimeMessage.parseMimeMessage(raw.byteInputStream(), false), owner, false, false)
            measureHeader()
            assertTrue(recipient.isShown)
            val heldLabel = recipient.text.toString()
            val heldHeight = header.height
            val expected = header.context.getString(R.string.message_view_recipients_format, firstRecipient)
            assertTrue("The indexed envelope uses the existing identity-first recipient formatter",
                heldLabel.startsWith(expected))
            val heading = header.senderHeading()
            toolbar.setHeadingView(heading)
            header.populate(MimeMessage.parseMimeMessage(raw.byteInputStream(), false), owner, false, false)
            measureHeader()
            assertTrue(recipient.isShown)
            assertEquals(heldLabel, recipient.text.toString())
            assertEquals(heldHeight, header.height)
            toolbar.clearHeadingView(heading)
        }
    }

    @Test
    fun newFullscreenIndexBindingClearsAnEarlierEnvelopeWithoutInventingRecipients() = exercise {
        assertIndexReplacesPreviousEnvelope(fullscreen = true)
    }

    @Test
    fun newSplitIndexBindingClearsEarlierRecipientsWhileRetainingInlineHeader() = exercise {
        assertIndexReplacesPreviousEnvelope(fullscreen = false)
    }

    @Test
    fun indexedSentRowClearsInlinePhotoAndStagesAuthorUntilSelection() = exercise {
        assertIndexedOutgoingSender("sent", fullscreen = false)
    }

    @Test
    fun indexedDraftRowClearsFullscreenPhotoAndStagesAuthorUntilSelection() = exercise {
        assertIndexedOutgoingSender("draft", fullscreen = true)
    }

    @Test
    fun indexedOutboxRowClearsInlinePhotoAndStagesAuthorUntilSelection() = exercise {
        assertIndexedOutgoingSender("outbox", fullscreen = false)
    }

    private fun Session.assertIndexedOutgoingSender(folder: String, fullscreen: Boolean) {
        val header = top.findViewById<MessageHeader>(R.id.header_container)
        top.messageHeaderView = header
        var selected = false
        top.isSelectedReader = { selected }
        val previousFullscreen = fullscreen || folder == "outbox"
        header.setSenderInToolbar(previousFullscreen)
        val preferences = org.koin.core.context.GlobalContext.get().get<MessageListPreferencesManager>()
        val saved = preferences.getConfig()
        val glyphConfig = mock<ContactLetterBitmapConfig> {
            on { hasDefaultBackgroundColor }.thenReturn(true)
            on { defaultBackgroundColor }.thenReturn(Color.rgb(50, 69, 160))
        }
        val pictures = spy(ContactPictureLoader(host, ContactLetterBitmapCreator(ContactLetterExtractor(), glyphConfig)))
        val photos = mock<ContactPhotoLoader>()
        loadKoinModules(module {
            single<ContactPictureLoader> { pictures }
            single<ContactImageBitmapDecoderFactory> { ContactImageBitmapDecoderFactory(photos) }
        })
        val glide = Glide.get(host.applicationContext)
        ContactPictureGlideModule().registerComponents(host.applicationContext, glide, glide.registry)
        try {
            preferences.save(saved.copy(isShowContactPicture = true, isShowContactName = false, isShowCorrespondentNames = false))
            val previous = "From: earlier@example.invalid\r\nSubject: Previous\r\n\r\nFixture"
            top.setHeaders(MimeMessage.parseMimeMessage(previous.byteInputStream(), false), account, false)
            val inline = header.findViewById<NativeContactAvatarView>(R.id.contact_picture)
            val heading = header.senderHeading() as ReaderSenderHeading
            val avatar = if (fullscreen) heading.avatar else inline
            val hidden = if (fullscreen) inline else heading.avatar
            val oldAvatar = if (previousFullscreen) heading.avatar else inline
            val target = com.bumptech.glide.request.target.DrawableImageViewTarget(avatar.imageView)
            val previousTarget = Glide.with(avatar.context).load(android.graphics.drawable.ColorDrawable(Color.MAGENTA))
                .into(oldAvatar.imageView)
            val previousRequest = checkNotNull(previousTarget.request)
            val sender = Address("actual-author@example.invalid")
            val recipient = Address("actual-recipient@example.invalid")
            val sentAccount = when (folder) {
                "sent" -> account.copy(sentFolderId = reference.folderId)
                "draft" -> account.copy(draftsFolderId = reference.folderId)
                else -> account
            }
            val resources = mock<app.smallthings.email.legacy.CoreResourceProvider> {
                on { contactDisplayNamePrefix() }.thenReturn(host.getString(R.string.message_to_label))
            }
            val helper = app.smallthings.email.legacy.helper.MessageHelper(resources, mock<ContactRepository>(), preferences)
            val mapper = MessageListItemMapper(helper, sentAccount, preferences, null)
            val details = mock<MessageDetailsAccessor> {
                on { isInOutbox }.thenReturn(folder == "outbox")
                on { id }.thenReturn(319L)
                on { folderId }.thenReturn(reference.folderId)
                on { messageServerId }.thenReturn(reference.uid)
                on { fromAddresses }.thenReturn(listOf(sender))
                on { toAddresses }.thenReturn(listOf(recipient))
                on { subject }.thenReturn("Indexed sent subject")
                on { preview }.thenReturn(PreviewResult.none())
                on { threadCount }.thenReturn(1)
            }
            val row = mapper.map(details)
            assertEquals(recipient, row.displayAddress)
            assertTrue(row.displayName.toString().contains(recipient.address))
            val page = spy(reader)
            doReturn(top).whenever(page).view
            val readerHost = mock<MessageHomeActivity>()
            whenever(readerHost.usesFullscreenReaderToolbar()).thenReturn(fullscreen)
            doReturn(readerHost).whenever(page).activity
            val toolbar = NativeMailToolbar(header.context)
            if (fullscreen) {
                host.addContentView(toolbar, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 120))
                whenever(readerHost.findViewById<NativeMailToolbar>(R.id.toolbar)).thenReturn(toolbar)
            }
            ReflectionHelpers.setField(page, "pendingEnvelopePartId", 41L)
            page.refreshLoadingHeader(MessageListInfo(listOf(row), false, false, false, false))
            val fromLabel = host.getString(R.string.message_details_from_section_title)
            assertEquals(fromLabel, header.findViewById<TextView>(R.id.from).text.toString())
            assertEquals(sender.address, header.findViewById<TextView>(R.id.reader_sender_address).text.toString())
            assertTrue("Prior sender Glide request must be cleared", previousRequest.isCleared)
            assertNull("Offscreen reader must have no photo request", target.request)
            assertTrue(avatar.imageView.drawable is app.smallthings.email.legacy.contacts.NativeContactAvatarDrawable)
            assertNull(hidden.imageView.drawable)
            assertEquals(if (fullscreen) View.GONE else View.VISIBLE, header.findViewById<TextView>(R.id.from).visibility)
            verify(pictures, never()).setReaderContactPicture(avatar, sender)
            val participants = header.findViewById<View>(R.id.participants_container)
            assertFalse(participants.isClickable)
            assertFalse(participants.isFocusable)
            selected = true
            top.resumeReaderPresentation()
            if (fullscreen) {
                ReflectionHelpers.callInstanceMethod<Unit>(page, "bindSenderHeading")
                assertTrue(heading.isAttachedToWindow)
                assertTrue(avatar.isAttachedToWindow)
                assertFalse(heading.isClickable)
                assertEquals("$fromLabel, ${sender.address}", heading.contentDescription.toString())
            }
            assertNotNull("Selection must start photo resolution on the visible presentation target", target.request)
            verify(pictures).setReaderContactPicture(avatar, sender)
            val active = checkNotNull(target.request)
            selected = false
            top.pauseSelectedFrame()
            assertTrue(active.isCleared)
            assertNull(target.request)
            assertTrue(avatar.imageView.drawable is app.smallthings.email.legacy.contacts.NativeContactAvatarDrawable)
            assertEquals("$fromLabel, ${sender.address}", header.senderHeading().contentDescription.toString())
        } finally {
            preferences.save(saved)
        }
    }

    private fun Session.assertIndexReplacesPreviousEnvelope(fullscreen: Boolean) {
        val header = top.findViewById<MessageHeader>(R.id.header_container)
        top.messageHeaderView = header
        top.isSelectedReader = { false }
        header.setSenderInToolbar(fullscreen)
        val preferences = org.koin.core.context.GlobalContext.get().get<MessageListPreferencesManager>()
        val original = preferences.getConfig()
        try {
            preferences.save(original.copy(isShowContactName = true, isShowCorrespondentNames = true))
            val previous = listOf("From: First Author <previous@example.invalid>, Second Author <second@example.invalid>", "To: previous-owner@example.invalid",
                "Subject: Previous indexed header", "", "Fixture body").joinToString("\r\n")
            top.setHeaders(MimeMessage.parseMimeMessage(previous.byteInputStream(), false), account, false)
            assertNotNull(ReflectionHelpers.getField<Any?>(top, "pendingHeaderNames"))
            assertEquals("previous@example.invalid", header.findViewById<TextView>(R.id.reader_sender_address).text.toString())
            val recipient = header.findViewById<TextView>(R.id.recipient_names)
            fun measureHeader() {
                header.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                header.layout(0, 0, header.measuredWidth, header.measuredHeight)
            }
            measureHeader()
            assertTrue(recipient.text.toString().contains("previous-owner@example.invalid"))

            val readerHost = mock<MessageHomeActivity>()
            whenever(readerHost.usesFullscreenReaderToolbar()).thenReturn(fullscreen)
            val page = spy(reader)
            doReturn(top).whenever(page).view
            doReturn(readerHost).whenever(page).activity
            val next = mock<MessageListItem>()
            whenever(next.messageReference).thenReturn(reference)
            whenever(next.account).thenReturn(account)
            whenever(next.subject).thenReturn("Current indexed header")
            whenever(next.displayName).thenReturn("Current correspondent")
            whenever(next.previewText).thenReturn("Current indexed preview")
            whenever(next.uniqueId).thenReturn(19L)
            whenever(next.databaseId).thenReturn(319L)
            whenever(next.threadCount).thenReturn(1)
            ReflectionHelpers.setField(page, "pendingEnvelopePartId", 41L)
            val previousNameBinding = ReflectionHelpers.getField<Long>(top, "headerBinding")
            page.refreshLoadingHeader(MessageListInfo(listOf(next), false, false, false, false))
            measureHeader()

            val sender = header.findViewById<TextView>(R.id.from)
            assertEquals("Current correspondent", sender.text.toString())
            val address = header.findViewById<TextView>(R.id.reader_sender_address)
            assertTrue(address.text.isEmpty())
            assertEquals(View.GONE, address.visibility)
            assertEquals(if (fullscreen) View.GONE else View.VISIBLE, sender.visibility)
            assertEquals("An indexed row must clear the previous envelope's recipients", "", recipient.text.toString())
            if (!fullscreen) {
                val participants = header.findViewById<View>(R.id.participants_container)
                val overflow = header.findViewById<View>(R.id.menu_overflow)
                assertEquals(View.VISIBLE, overflow.visibility)
                assertFalse(overflow.isEnabled)
                assertFalse(participants.isClickable)
                assertFalse(participants.isFocusable)
            }
            assertEquals(previousNameBinding + 1, ReflectionHelpers.getField<Long>(top, "headerBinding"))
            assertNull(ReflectionHelpers.getField<Any?>(top, "pendingHeaderNames"))
            assertTrue(top.findViewById<TextView>(R.id.reader_pending_body_cover).text.isNullOrEmpty())
        } finally {
            preferences.save(original)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun readerGeneratedSenderAvatarDrawsSharedGrainAcrossPaletteReloads() = exercise {
        val fallbackColor = Color.rgb(50, 69, 160)
        val config = mock<ContactLetterBitmapConfig> {
            on { hasDefaultBackgroundColor }.thenReturn(true)
            on { defaultBackgroundColor }.thenReturn(fallbackColor)
        }
        val pictures = ContactPictureLoader(host, ContactLetterBitmapCreator(ContactLetterExtractor(), config))
        // The generated app registry captures its decoder dependencies at first use.
        // Install this fixture's recording photo lookup before that registry is created.
        Glide.tearDown()
        val sender = Address("reader-avatar@example.invalid", "Q")
        val photoLookups = AtomicInteger()
        val photos = mock<ContactPhotoLoader>()
        whenever(photos.loadContactPhoto(sender.address)).thenAnswer {
            photoLookups.incrementAndGet()
            null
        }
        loadKoinModules(module {
            single<ContactPictureLoader> { pictures }
            single<ContactImageBitmapDecoderFactory> { ContactImageBitmapDecoderFactory(photos) }
        })
        val themed = android.view.ContextThemeWrapper(host, ThemeR.style.Theme2_Main_Light)
        val header = LayoutInflater.from(themed).inflate(R.layout.message_view_header, null) as MessageHeader
        val message = MimeMessage().apply { setFrom(sender) }
        host.setContentView(header)
        val avatar = header.findViewById<NativeContactAvatarView>(R.id.contact_picture)
        val imageView = avatar.imageView
        val exact = View.MeasureSpec.makeMeasureSpec(64, View.MeasureSpec.EXACTLY)
        // Size the real Glide target before the request. This test manually mounts the header
        // while the normal reader traversal and choreographer are paused.
        imageView.layoutParams = FrameLayout.LayoutParams(64, 64)
        avatar.measure(exact, exact)
        avatar.layout(0, 0, 64, 64)
        imageView.measure(exact, exact)
        imageView.layout(0, 0, 64, 64)
        assertTrue("Reader picture target must have real bounds", imageView.width == 64 && imageView.height == 64)
        assertSame(pictures, org.koin.core.context.GlobalContext.get().get<ContactPictureLoader>())
        val preferences = org.koin.core.context.GlobalContext.get().get<MessageListPreferencesManager>()
        val originalPreferences = preferences.getConfig()

        val loadFailure = AtomicReference<GlideException>()
        val requestManager = Glide.with(imageView.context)
        requestManager.addDefaultRequestListener(object : RequestListener<Any> {
            override fun onLoadFailed(
                e: GlideException?,
                model: Any?,
                target: Target<Any>,
                isFirstResource: Boolean,
            ): Boolean {
                if (e != null) loadFailure.set(e)
                return false
            }

            override fun onResourceReady(
                resource: Any,
                model: Any,
                target: Target<Any>?,
                dataSource: DataSource,
                isFirstResource: Boolean,
            ): Boolean = false
        })
        requestManager.resumeRequests()
        check(!requestManager.isPaused)
        fun awaitDrawable(previous: Drawable? = null): Drawable {
            val deadline = System.nanoTime() + 5_000_000_000L
            do {
                advance(16)
                imageView.viewTreeObserver.dispatchOnPreDraw()
                loadFailure.get()?.let { throw IllegalStateException("Reader avatar Glide request failed", it) }
                imageView.drawable?.takeIf { it !== previous }?.let { return it }
                Thread.sleep(10)
            } while (System.nanoTime() < deadline)
            error("Reader avatar was not delivered; photo lookups=${photoLookups.get()}, request manager paused=${requestManager.isPaused}, " +
                "target attached=${imageView.isAttachedToWindow}, size=${imageView.width}x${imageView.height}")
        }
        fun sample(drawable: android.graphics.drawable.Drawable): Set<Int> {
            val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            val previous = Rect(drawable.bounds)
            try {
                drawable.setBounds(0, 0, 64, 64)
                drawable.draw(Canvas(image))
                // Interior of the opaque fallback, away from the Q glyph and circular perimeter.
                return (5..12).flatMap { y -> (8..55).map { x -> image.getPixel(x, y) } }.toSet()
            } finally {
                drawable.bounds = previous
                image.recycle()
            }
        }

        try {
            preferences.save(originalPreferences.copy(isShowContactPicture = true))
            header.populate(message, account, false, false)
            val original = awaitDrawable()
            assertTrue("Real fallback decoder must reach the photo lookup", photoLookups.get() > 0)
            NoiseTexture.prepare()
            val deadline = System.nanoTime() + 5_000_000_000L
            while (NoiseTexture.shader(NoiseDrawable.SEED_BACKGROUND) == null && System.nanoTime() < deadline) {
                Thread.sleep(10)
            }
            check(NoiseTexture.shader(NoiseDrawable.SEED_BACKGROUND) != null) { "Shared grain tile did not become ready" }

            val light = sample(original)
            assertTrue("Generated reader sender avatar must render non-flat grain", light.size > 1)
            val dark = android.view.ContextThemeWrapper(host, ThemeR.style.Theme2_Main_Dark)
            themed.theme.setTo(dark.theme)
            header.dispatchConfigurationChanged(Configuration(themed.resources.configuration))
            val rebound = awaitDrawable(original)
            val darkPixels = sample(rebound)
            assertTrue("Rebound reader avatar must still render grain", darkPixels.size > 1)
            assertTrue("Reader avatar must follow the new foreground grain palette", light != darkPixels)
        } finally {
            requestManager.clear(imageView)
            Glide.tearDown()
            preferences.save(originalPreferences)
        }
    }

    @Test
    fun hiddenAccountBadgeSkipsConstructionAndVisibleRebindRetainsItsRow() = exercise {
        val header = top.findViewById<MessageHeader>(R.id.header_container)
        val message = MimeMessage().apply { setFrom(Address("sender@example.invalid", "Synthetic sender")) }
        val first = UiFakeLegacyAccount.create(name = "First")
        val other = UiFakeLegacyAccount.create(id = AccountIdFactory.create(), name = "Second")
        val second = other.copy(profile = other.profile.copy(color = Color.BLACK))
        val rows = header.findViewById<ViewGroup>(R.id.reader_header_footer)
        val index = rows.indexOfChild(header.findViewById<View>(R.id.reader_account_badge_stub))
        repeat(2) { header.populate(message, first, false, false) }
        header.dispatchConfigurationChanged(header.resources.configuration)
        assertNull(header.findViewById<View>(R.id.account_name))
        val stub = rows.getChildAt(index) as ViewStub
        val params = stub.layoutParams as LinearLayout.LayoutParams

        header.context.setTheme(ThemeR.style.Theme2_Main_Dark)
        header.populate(message, first, false, true)
        val badge = header.findViewById<NativeReaderAccountBadge>(R.id.account_name)
        assertSame(badge, rows.getChildAt(index))
        assertSame(params, badge.layoutParams)
        assertEquals(android.view.Gravity.START, params.gravity)
        assertEquals("First", badge.text.toString())
        assertFalse(badge.isFocusable || badge.isClickable)
        val firstInk = badge.currentTextColor
        val size = badge.textSize
        header.populate(message, second, false, true)
        assertEquals("Second", badge.text.toString())
        assertTrue(firstInk != badge.currentTextColor)
        header.populate(message, second, false, false)
        assertEquals(View.GONE, badge.visibility)

        badge.textSize = 40f
        header.context.setTheme(ThemeR.style.Theme2_Main_Light)
        header.dispatchConfigurationChanged(header.resources.configuration)
        header.populate(message, first, false, true)
        assertSame(badge, header.findViewById<View>(R.id.account_name))
        assertEquals(View.VISIBLE, badge.visibility)
        assertEquals("First", badge.text.toString())
        assertEquals(size, badge.textSize, 0.1f)
        assertEquals(firstInk, badge.currentTextColor)
    }

    @Test
    fun attachmentFreeHeaderNeverCreatesSummaryControls() = exercise {
        val header = top.findViewById<MessageHeader>(R.id.header_container)
        header.hideAttachmentSummary()
        header.dispatchConfigurationChanged(header.resources.configuration)
        assertNull(header.findViewById<View>(R.id.attachment_summary_container))
        assertNull(header.findViewById<View>(R.id.view_all_attachments))
    }

    @Test
    fun firstAttachmentMountsOrderedStyledRowAndRebindUsesCurrentListener() = exercise {
        val header = top.findViewById<MessageHeader>(R.id.header_container)
        val rows = header.findViewById<ViewGroup>(R.id.reader_header_footer)
        val stub = header.findViewById<View>(R.id.reader_attachment_summary_stub)
        val index = rows.indexOfChild(stub)
        val params = stub.layoutParams
        assertEquals(R.id.reader_account_badge_stub, rows.getChildAt(index - 2).id)
        assertEquals(R.id.reader_show_pictures_stub, rows.getChildAt(index - 1).id)
        header.visibility = View.VISIBLE
        header.context.setTheme(ThemeR.style.Theme2_Main_Dark)
        val dark = header.context.reverbUiEnvironment()
        assertTrue(dark.darkTheme)
        val firstListener = mock<MessageHeaderClickListener>()
        header.setMessageHeaderClickListener(firstListener)
        header.setAttachmentSummary("first.txt (12 B)", "View")
        val row = header.findViewById<ViewGroup>(R.id.attachment_summary_container)
        val action = row.findViewById<TextView>(R.id.view_all_attachments)
        val summary = row.findViewById<TextView>(R.id.attachment_summary_text)
        assertNotNull(summary.compoundDrawablesRelative[0])
        assertSame(row, rows.getChildAt(index))
        assertEquals(params.width, row.layoutParams.width)
        assertEquals(params.height, row.layoutParams.height)
        assertEquals(params.javaClass, row.layoutParams.javaClass)
        assertEquals(View.VISIBLE, row.visibility)
        assertEquals("first.txt (12 B)", summary.text.toString())
        assertEquals("View", action.text.toString())
        assertPaperclipTint(summary, dark.colors.muted)
        assertEquals(dark.colors.pageControls.muted, summary.currentTextColor)
        assertEquals(dark.colors.pageControls.accent, action.currentTextColor)
        for (clickOwner in listOf(row, action)) {
            assertTrue(clickOwner.isShown)
            val actions = clickOwner.createAccessibilityNodeInfo().actionList
            assertTrue(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK in actions)
        }
        assertTrue(action.performClick())
        verify(firstListener).onViewAllAttachmentsClick()

        header.hideAttachmentSummary()
        assertEquals(View.GONE, row.visibility)
        checkNotNull(summary.compoundDrawablesRelative[0]).colorFilter =
            PorterDuffColorFilter(Color.MAGENTA, PorterDuff.Mode.SRC_IN)
        header.context.setTheme(ThemeR.style.Theme2_Main_Light)
        val light = header.context.reverbUiEnvironment()
        assertFalse(light.darkTheme)
        assertTrue(dark.colors.muted != light.colors.muted)
        header.dispatchConfigurationChanged(header.resources.configuration)
        assertPaperclipTint(summary, light.colors.muted)
        assertEquals(light.colors.pageControls.muted, summary.currentTextColor)
        assertEquals(light.colors.pageControls.accent, action.currentTextColor)
        val nextListener = mock<MessageHeaderClickListener>()
        header.setMessageHeaderClickListener(nextListener)
        header.setAttachmentSummary("2 attachments", "View all")
        assertSame(row, header.findViewById<View>(R.id.attachment_summary_container))
        assertEquals("2 attachments", summary.text.toString())
        assertEquals("View all", action.text.toString())
        assertTrue(row.performClick())
        verify(nextListener).onViewAllAttachmentsClick()
        verify(firstListener, times(1)).onViewAllAttachmentsClick()
    }

    @Test
    fun compactHeaderRendersInLightAndDarkWithNarrowRtlGeometry() = exercise {
        renderCompactHeader(ContextThemeWrapper(host, ThemeR.style.Theme2_Main_Light), "light", 344, false)
        renderCompactHeader(ContextThemeWrapper(host, ThemeR.style.Theme2_Main_Dark), "dark", 344, false)
        val configuration = Configuration(host.resources.configuration).apply {
            fontScale = 2f
            setLocale(Locale.forLanguageTag("ar"))
        }
        val context = ContextThemeWrapper(host.createConfigurationContext(configuration), ThemeR.style.Theme2_Main_Dark)
        // The icon and full Arabic action need 242px. At 320px the badge gets 34px;
        // a 346px header gives its 59px two-letter label enough space.
        renderCompactHeader(context, "dark-2x-rtl-346", 346, true)
        renderCompactHeader(context, "dark-2x-rtl-320", 320, true, expectInline = false)
        renderCompactHeader(context, "dark-2x-rtl", 168, true, expectInline = false)
    }

    @Test
    fun remoteImageActionFitsInlineWithReceivingAccountInLightDarkAndLargeRtl() = exercise(focusWindow = true) {
        renderReceivingAccountConsent(ContextThemeWrapper(host, ThemeR.style.Theme2_Main_Light), "light", 320, false)
        renderReceivingAccountConsent(ContextThemeWrapper(host, ThemeR.style.Theme2_Main_Dark), "dark", 320, false)
        val configuration = Configuration(host.resources.configuration).apply {
            fontScale = 2f
            setLocale(Locale.forLanguageTag("ar"))
        }
        val context = ContextThemeWrapper(host.createConfigurationContext(configuration), ThemeR.style.Theme2_Main_Dark)
        renderReceivingAccountConsent(context, "dark-2x-rtl", 346, true, accountName = "IM")
        renderReceivingAccountConsent(context, "dark-2x-rtl-320", 320, true, expectInline = false, accountName = "IM")
        renderReceivingAccountConsent(context, "dark-2x-rtl-badge-boundary", 320, true,
            expectInline = false, accountName = "MMMMMMMMMMMMMMMMMMMM", probeBadgeBoundary = true)
        renderReceivingAccountConsent(context, "dark-2x-rtl-narrow", 168, true, expectInline = false)
    }

    @Test
    fun remoteImageActionOverflowsWhenOnlyOneAccountLetterFitsAfterBidiMarks() = exercise(focusWindow = true) {
        val config = Configuration(host.resources.configuration).apply {
            fontScale = 2f
            setLocale(Locale.forLanguageTag("ar"))
        }
        val context = ContextThemeWrapper(host.createConfigurationContext(config), ThemeR.style.Theme2_Main_Dark)
        renderReceivingAccountConsent(context, "dark-2x-rtl-bidi-prefix", 320, true,
            expectInline = false, accountName = "\u200F\u200FMMMMMMMMMMMMMMMMMMMM",
            probeBadgeBoundary = true, probeBidiPrefix = true)
    }

    private fun consentWidthDetails(footer: ReaderHeaderFooter, badge: NativeReaderAccountBadge, row: View,
        action: NativeXmlButton): String {
        val startMargin = (badge.layoutParams as ViewGroup.MarginLayoutParams).marginStart
        val preferredWidth = action.preferredWidth(compact = false)
        val gap = (8 * footer.resources.displayMetrics.density).roundToInt()
        val room = footer.measuredWidth - startMargin - gap - preferredWidth - row.paddingStart - row.paddingEnd
        return "footer=${footer.measuredWidth}, action='${action.text}' preferred=$preferredWidth " +
            "label=${action.label.maxIntrinsicTextWidth()}px, wrapper=${row.paddingStart}+${row.paddingEnd}, " +
            "margin/gap=$startMargin/$gap, badge room=$room actual=${badge.measuredWidth} " +
            "padding=${badge.paddingStart}+${badge.paddingEnd} textSize=${badge.textSize}, " +
            "actionLines=${action.label.currentParagraph?.lineCount}"
    }

    private fun Session.renderReceivingAccountConsent(
        context: Context,
        mode: String,
        width: Int,
        rtl: Boolean,
        expectInline: Boolean = true,
        accountName: String = "A long receiving account label",
        probeBadgeBoundary: Boolean = false,
        probeBidiPrefix: Boolean = false,
    ) {
        val header = LayoutInflater.from(context).inflate(R.layout.message_view_header, null) as MessageHeader
        populateConsentFixtureHeader(header, rtl)
        header.setSenderInToolbar(true)
        header.setAttachmentSummary(if (rtl) "١ مرفق" else "1 attachment", if (rtl) "عرض" else "View")
        val attachment = header.findViewById<View>(R.id.attachment_summary_container)
        header.bindAccountIndicator(UiFakeLegacyAccount.create(name = accountName), true)
        val badge = header.findViewById<NativeReaderAccountBadge>(R.id.account_name)
        val row = header.findViewById<ViewStub>(R.id.reader_show_pictures_stub).inflate()
        var activations = 0
        val action = row.findViewById<NativeXmlButton>(R.id.show_pictures).apply { setOnClickListener { activations++ } }
        val footer = header.findViewById<ReaderHeaderFooter>(R.id.reader_header_footer)
        val toolbar = NativeMailToolbar(context).apply {
            setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            setHeadingView(header.senderHeading() as ReaderSenderHeading)
        }
        val overflowAction = toolbar.menu.add(Menu.NONE, R.id.show_remote_images_from_menu, Menu.NONE, action.text)
            .apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
                isVisible = false
                setOnMenuItemClickListener {
                    activations++
                    true
                }
            }
        toolbar.bindMenu(toolbar.menu)
        val ui = context.reverbUiEnvironment()
        val hostContent = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            ui.appearance.backdrops.attachPage(this, ui.colors)
            addView(toolbar)
            addView(header)
        }
        host.setContentView(hostContent)
        advance(32)
        val layoutWidth = if (probeBadgeBoundary) {
            val density = context.resources.displayMetrics.density
            val badgeMargins = badge.layoutParams as ViewGroup.MarginLayoutParams
            val minimumBadgeWidth = maxOf((48 * density).roundToInt(),
                badge.paddingStart + badge.paddingEnd + badge.textSize.roundToInt())
            val actionWidth = action.preferredWidth(compact = false) + row.paddingStart + row.paddingEnd
            fun measureBadge(candidateWidth: Int): android.text.Layout {
                badge.forceLayout()
                badge.measure(View.MeasureSpec.makeMeasureSpec(candidateWidth, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                return checkNotNull(badge.layout)
            }
            val candidateWidth = if (probeBidiPrefix) {
                // The two format marks do not paint. Probe for a real layout retaining exactly one M.
                val limit = minimumBadgeWidth + (badge.textSize * 2).roundToInt()
                checkNotNull((minimumBadgeWidth..limit).firstOrNull { candidate ->
                    val label = measureBadge(candidate)
                    val visibleEnd = label.getEllipsisStart(0)
                    label.getEllipsisCount(0) > 0 && visibleEnd > 2 &&
                        badge.text.subSequence(0, visibleEnd).count { it == 'M' } == 1
                }) { "Could not fit exactly one M beside the format marks" }
            } else {
                val label = measureBadge(minimumBadgeWidth)
                assertTrue(label.getEllipsisCount(0) > 0 && label.getEllipsisStart(0) < 2)
                minimumBadgeWidth
            }
            badgeMargins.marginStart + (8 * density).roundToInt() + actionWidth + candidateWidth
        } else {
            width
        }
        // The real window also traverses during menu publication. Keep its width identical to the manual pass.
        hostContent.layoutParams = hostContent.layoutParams.apply {
            this.width = layoutWidth
            height = ViewGroup.LayoutParams.WRAP_CONTENT
        }
        fun layout() {
            hostContent.measure(View.MeasureSpec.makeMeasureSpec(layoutWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            hostContent.layout(0, 0, layoutWidth, hostContent.measuredHeight)
        }
        footer.placeConsent(View.VISIBLE)
        layout()
        if (probeBidiPrefix) recordCompactHeader(hostContent, "consent-bidi-initial", mode)
        assertEquals("Inline mode at $mode / $layoutWidth: ${consentWidthDetails(footer, badge, row, action)}", expectInline, footer.isConsentInline)
        assertEquals(badge.text.toString(), badge.createAccessibilityNodeInfo().text.toString())
        assertTrue(attachment.isShown && attachment.height >= 48)
        if (!expectInline) {
            assertTrue(footer.isConsentInOverflow)
            assertFalse(action.isShown || action.mergedRowAccessibility.isNodePresent())
            assertTrue(badge.bottom <= attachment.top)
            overflowAction.isVisible = true
            assertEquals(context.getString(R.string.message_view_show_remote_images_action), overflowAction.title)
            // The toolbar posts its native action refresh after the MenuItem visibility change.
            advance(32)
            hostContent.forceLayout()
            header.forceLayout()
            footer.forceLayout()
            layout()
            fun visibleAccountPrefixEnd(): Int {
                val label = checkNotNull(badge.layout)
                return if (label.getEllipsisCount(0) == 0) label.getLineVisibleEnd(0) else label.getEllipsisStart(0)
            }
            fun visibleAccountLetters(): Int =
                badge.text.subSequence(0, visibleAccountPrefixEnd()).count { it.isLetterOrDigit() }

            if (probeBadgeBoundary) {
                fun resizeFromWindow(targetWidth: Int) {
                    hostContent.layoutParams = hostContent.layoutParams.apply { this.width = targetWidth }
                    advance(32)
                    assertEquals("Mounted header width after resize", targetWidth, hostContent.width)
                    assertEquals("Footer width after resize", targetWidth, footer.width)
                }

                overflowAction.isVisible = false
                resizeFromWindow(maxOf(width, layoutWidth + 128))
                val wideLabel = checkNotNull(badge.layout)
                val wideState = "$mode at ${footer.width}px, badge ${badge.width}px, " +
                    "${wideLabel.ellipsizedWidth}px label width, ${visibleAccountLetters()} visible letters, " +
                    "inline ${footer.isConsentInline}, overflow ${footer.isConsentInOverflow}, action shown ${action.isShown}"
                recordCompactHeader(hostContent, "consent-resized-wide", mode)
                assertTrue("Wider header can display the complete action and a readable badge: $wideState",
                    footer.isConsentInline && action.isShown && !footer.isConsentInOverflow &&
                        visibleAccountLetters() >= 2)
                assertFalse(toolbar.canShowOverflowMenu())

                resizeFromWindow(layoutWidth)
                recordCompactHeader(hostContent, "consent-resized-boundary", mode)
                assertTrue("Returning to the pinned boundary must hide the inline action and preserve overflow",
                    footer.isConsentInOverflow && !footer.isConsentInline && !action.isShown)
                overflowAction.isVisible = true
                advance(32)
                layout()
            }
            val visibleEnd = visibleAccountPrefixEnd()
            val state = "$mode at ${footer.width}px, badge ${badge.width}px, " +
                "visible label end $visibleEnd, inline ${footer.isConsentInline}, " +
                "overflow ${footer.isConsentInOverflow}, action shown ${action.isShown}"
            recordCompactHeader(hostContent, "consent-overflow", mode)
            assertEquals("Footer width after the window traversal", layoutWidth, footer.width)
            assertTrue("Overflow remains the only placement after another measure: $state",
                footer.isConsentInOverflow && !footer.isConsentInline)
            assertEquals("Inline action container after the window traversal: $state", View.GONE, row.visibility)
            assertFalse("Inline action accessibility after the window traversal: $state",
                action.isShown || action.mergedRowAccessibility.isNodePresent())
            assertTrue("Readable account label after the window traversal: $state", visibleAccountLetters() >= 2)
            if (probeBadgeBoundary) {
                val badgePixels = pixelsWithin(hostContent, badge)
                val ink = badge.currentTextColor
                val fillContrast = badgePixels.count {
                    Color.alpha(it) == 255 && ColorUtils.calculateContrast(ink, it) >= 4.5
                }
                val inkPixels = badgePixels.count { it == ink }
                val paintEvidence = "scroll ${badge.scrollX},${badge.scrollY}, ink #${Integer.toHexString(ink)}, " +
                    "ink pixels $inkPixels, pixels with 4.5:1 contrast $fillContrast/${badgePixels.size}"
                System.getProperty("emailGraphicsEvidenceDir")?.let {
                    val target = Paths.get(it).toRealPath().resolve("reader-badge-paint-$mode.tsv")
                    Files.writeString(target,
                        "scroll_x\tscroll_y\tink\tink_pixels\tcontrast_pixels\ttotal_pixels\n" +
                            "${badge.scrollX}\t${badge.scrollY}\t${Integer.toHexString(ink)}\t" +
                            "$inkPixels\t$fillContrast\t${badgePixels.size}\n", StandardOpenOption.CREATE_NEW)
                }
                if (!probeBidiPrefix) assertEquals("Ordinary account is the zero-scroll control", 0, badge.scrollX)
                assertTrue("Painted account label and surface after RTL layout: $state, $paintEvidence",
                    inkPixels > 0 && fillContrast > badgePixels.size / 2)
            }
            val overflowDescription = context.getString(androidx.appcompat.R.string.abc_action_menu_overflow_description)
            assertTrue("Overflow anchor is visible at $mode",
                toolbar.descendants.any { it.isShown && it.contentDescription == overflowDescription })
            assertTrue("Overflow command is available at $mode", toolbar.canShowOverflowMenu())
            assertTrue("Native overflow opens at $mode", toolbar.showOverflowMenu())
            assertTrue(toolbar.menu.performIdentifierAction(overflowAction.itemId, 0))
            assertEquals(1, activations)
            toolbar.hideOverflowMenu()
            return
        }
        assertTrue(action.width >= 48 && action.height >= 48 && action.isFocusable)
        assertTrue(action.mergedRowAccessibility.isNodePresent())
        val node = checkNotNull(action.createAccessibilityNodeInfo())
        assertEquals("android.widget.Button", node.className.toString())
        assertEquals(context.getString(R.string.message_view_show_remote_images_action), node.contentDescription.toString())
        assertTrue(node.isVisibleToUser && node.isScreenReaderFocusable &&
            node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
        val paragraph = checkNotNull(action.label.currentParagraph)
        assertFalse(paragraph.didExceedMaxLines)
        assertEquals(1, paragraph.lineCount)
        val accountLayout = checkNotNull(badge.layout)
        if (accountLayout.getEllipsisCount(0) != 0) {
            assertTrue(badge.text.subSequence(0, accountLayout.getEllipsisStart(0)).trim().length >= 2)
        }
        assertTrue(if (rtl) row.right <= badge.left else badge.right <= row.left)
        assertTrue(maxOf(badge.bottom, row.bottom) <= attachment.top)
        assertTrue(attachment.bottom == footer.height && attachment.top < badge.height + row.height)
        assertFalse(toolbar.canShowOverflowMenu())
        val visibleHeight = header.height
        val visibleBadgeWidth = badge.width
        recordCompactHeader(hostContent, "consent-inline", mode)
        val idlePixel = remoteOutlinePixel(hostContent, action)
        assertTrue("Inline image action accepts keyboard focus", action.requestFocusFromTouch())
        val focusContrast = ColorUtils.calculateContrast(remoteOutlinePixel(hostContent, action), idlePixel)
        assertTrue("Inline image action has visible keyboard focus in $mode: $focusContrast", focusContrast >= 3.0)
        recordCompactHeader(hostContent, "consent-inline-focused", mode)
        assertTrue(action.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(1, activations)
        footer.placeConsent(View.INVISIBLE)
        layout()
        assertEquals(visibleHeight, header.height)
        assertTrue(badge.width >= visibleBadgeWidth)
        assertFalse(action.mergedRowAccessibility.isNodePresent())
        recordCompactHeader(hostContent, "consent-resolved", mode)
    }

    private fun populateConsentFixtureHeader(header: MessageHeader, rtl: Boolean = false) {
        header.setSubject(if (rtl) "تأكيد الموعد" else "Schedule confirmation")
        header.findViewById<TextView>(R.id.from).text = if (rtl) "سارة أحمد" else "Alex Rivera"
        header.findViewById<TextView>(R.id.date).text = if (rtl) "٢٦ نوفمبر" else "26 November"
        header.findViewById<RecipientNamesView>(R.id.recipients)
            .setRecipients(listOf(if (rtl) "فريق الدعم" else "Support team"), 1)
        header.findViewById<ImageView>(R.id.flagged).isSelected = true
    }

    private fun Session.renderCompactHeader(context: Context, mode: String, width: Int, rtl: Boolean,
        expectInline: Boolean = true) {
        val direction = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        val header = LayoutInflater.from(context).inflate(R.layout.message_view_header, null) as MessageHeader
        val subject = header.findViewById<TextView>(R.id.subject)
        val star = header.findViewById<ImageView>(R.id.flagged)
        val from = header.findViewById<TextView>(R.id.from)
        val date = header.findViewById<TextView>(R.id.date)
        val participants = header.findViewById<View>(R.id.participants_container)
        val recipients = header.findViewById<RecipientNamesView>(R.id.recipients)
        // This geometry fixture assigns each synthetic header field independently.
        // The account-switch regression exercises production populate and first-use binding.
        val rows = header.findViewById<ReaderHeaderFooter>(R.id.reader_header_footer)
        val badge = header.findViewById<NativeReaderAccountBadge>(R.id.account_name)
            ?: header.findViewById<ViewStub>(R.id.reader_account_badge_stub).inflate() as NativeReaderAccountBadge
        header.bindIndexedSender(Address("author@example.invalid"), "Correspondent", false, false)
        header.setSubject("A synthetic message with a subject")
        date.text = "26 November"
        recipients.setRecipients(listOf("Recipient"), 1)
        badge.text = if (rtl) "IM" else "Receiving account"
        badge.setAccountColor(Color.rgb(86, 115, 150))
        assertEquals(View.VISIBLE, date.visibility)
        star.isSelected = true
        header.setAttachmentSummary("1 attachment", "View")
        val attachment = header.findViewById<View>(R.id.attachment_summary_container)
        val pictures = header.findViewById<ViewStub>(R.id.reader_show_pictures_stub).inflate()
        val remoteAction = pictures.findViewById<NativeXmlButton>(R.id.show_pictures).apply { setOnClickListener { } }
        val toolbar = NativeMailToolbar(context)
        val ui = context.reverbUiEnvironment()
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = direction
            ui.appearance.backdrops.attachPage(this, ui.colors)
            addView(toolbar)
            addView(header)
        }
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
        toolbar.navigationContentDescription = "Back"
        toolbar.setNavigationOnClickListener { }
        val menu = toolbar.menu
        menu.add(Menu.NONE, R.id.delete, Menu.NONE, "Delete")
            .setIcon(app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons.Outlined.Delete)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(Menu.NONE, R.id.toggle_unread, Menu.NONE, "Mark as unread")
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        val overflowConsent = menu.add(Menu.NONE, R.id.show_remote_images_from_menu, Menu.NONE, remoteAction.text)
            .apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
                isVisible = false
            }
        toolbar.bindMenu(menu)
        rows.placeConsent(View.VISIBLE)
        host.setContentView(content)
        advance(32)

        fun layout() {
            content.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            content.layout(0, 0, width, content.measuredHeight)
        }

        fun bounds(vararg views: View): String = views.joinToString("\t") {
            val location = IntArray(2).also(it::getLocationInWindow)
            "${location[0]},${location[1]},${it.width},${it.height}"
        }

        layout()
        assertEquals(View.VISIBLE, from.visibility)
        assertTrue(participants.isClickable && participants.isFocusable)
        val inlineAddress = header.findViewById<TextView>(R.id.reader_sender_address)
        assertTrue(inlineAddress.isShown && inlineAddress.height > 0)
        assertEquals(from.left, inlineAddress.left)
        assertEquals(from.right, inlineAddress.right)
        assertTrue(inlineAddress.top >= from.bottom && date.top >= inlineAddress.bottom)
        val inlineHeight = content.height
        val inlineMetrics = bounds(toolbar, header, subject, star, date, recipients, badge, pictures)
        recordCompactHeader(content, "inline", mode)

        header.setSenderInToolbar(true)
        val heading = header.senderHeading() as ReaderSenderHeading
        heading.showAvatar(true)
        heading.avatar.setImageResource(android.R.drawable.ic_menu_myplaces)
        toolbar.setHeadingView(heading)
        layout()

        assertEquals(direction, subject.layoutDirection)
        assertEquals("Host must exercise actual RTL ConstraintLayout geometry", direction, (star.parent as View).layoutDirection)
        assertEquals(View.GONE, from.visibility)
        assertEquals(View.GONE, header.findViewById<View>(R.id.menu_overflow).visibility)
        assertEquals("Correspondent, author@example.invalid", heading.contentDescription)
        assertEquals("author@example.invalid", heading.address.text.toString())
        if (rtl && width == 320) {
            assertEquals(View.GONE, heading.avatar.visibility)
            val line = checkNotNull(heading.address.layout)
            val firstHidden = line.getEllipsisStart(0)
            val lastHidden = firstHidden + line.getEllipsisCount(0)
            assertTrue("Visible mailbox must retain @ and distinguishing domain characters", line.getEllipsisCount(0) == 0 ||
                firstHidden > heading.address.text.indexOf('@') && lastHidden < heading.address.text.indexOf(".invalid"))
        }
        assertEquals(heading.sender.left, heading.address.left)
        assertTrue(heading.address.top >= heading.sender.bottom)
        assertTrue(heading.address.height > 0 && heading.address.bottom <= (heading.address.parent as View).height)
        assertTrue(heading.isClickable && heading.isFocusable && heading.height >= 48)
        assertFalse(participants.isClickable || participants.isFocusable)
        assertTrue("Details touch width at ${width}px: ${heading.width}", heading.width >= 48)
        assertTrue("Sender needs space for more than an ellipsis", heading.sender.width >= 48)
        assertEquals("Delete placement at ${width}px", !rtl,
            toolbar.descendants.any { it.id == R.id.delete && it.isShown })
        assertTrue(subject.width > 0 && star.width >= 48)
        val subjectRow = subject.parent as View
        assertSame(header, subjectRow.parent)
        assertNull("Subject row must not paint a card", subjectRow.background)
        assertNull("Header must expose the app reader backdrop", header.background)
        val titleTop = subject.top + subject.paddingTop
        assertTrue(subject.height >= 48 && star.height >= 48 && titleTop in star.top until star.bottom)
        assertTrue(subject.createAccessibilityNodeInfo().isHeading)
        assertEquals("android.widget.ImageButton", star.accessibilityClassName.toString())
        val starInk = checkNotNull(star.imageTintList)
        assertEquals(ui.colors.primary, starInk.getColorForState(star.drawableState, starInk.defaultColor))
        assertSame(rows, pictures.parent)
        assertSame(rows, badge.parent)
        assertTrue(rows.indexOfChild(pictures) > rows.indexOfChild(badge))
        assertSame(rows, attachment.parent)
        assertTrue(rows.indexOfChild(attachment) > rows.indexOfChild(pictures))
        assertTrue(attachment.isShown && attachment.height >= 48)
        val attachmentLabel = attachment.findViewById<TextView>(R.id.attachment_summary_text)
        val attachmentAction = attachment.findViewById<View>(R.id.view_all_attachments)
        assertPaperclipTint(attachmentLabel, ui.colors.muted)
        assertTrue(attachmentAction.width >= 48 && attachmentAction.height >= 48)
        if (width == 168) {
            assertTrue(attachmentLabel.bottom <= attachmentAction.top)
            val labelLayout = checkNotNull(attachmentLabel.layout)
            assertTrue(labelLayout.getLineVisibleEnd(0) >= 1 && labelLayout.getEllipsisCount(0) == 0)
        }
        assertTrue(badge.bottom <= attachment.top)
        assertEquals("Inline consent in $mode at ${width}px: ${consentWidthDetails(rows, badge, pictures, remoteAction)}",
            expectInline, rows.isConsentInline)
        assertEquals("Overflow consent in $mode at ${width}px", !expectInline, rows.isConsentInOverflow)
        if (rows.isConsentInline) {
            assertTrue(pictures.bottom <= attachment.top)
            assertTrue(if (rtl) pictures.right <= badge.left else badge.right <= pictures.left)
        } else {
            assertFalse(remoteAction.isShown || remoteAction.mergedRowAccessibility.isNodePresent())
            overflowConsent.isVisible = true
            assertEquals(context.getString(R.string.message_view_show_remote_images_action), overflowConsent.title)
        }
        assertTrue("Subject and star overlap in $mode: ${bounds(subject, star)}",
            if (rtl) subject.left >= star.right else subject.right <= star.left)
        assertTrue(badge.width > 0 && badge.right <= header.width)
        assertTrue(toolbar.descendants.any {
            it.isShown && it.contentDescription == context.getString(androidx.appcompat.R.string.abc_action_menu_overflow_description)
        })
        if (rows.isConsentInline) {
            assertTrue(remoteAction.isFocusable && remoteAction.width >= 48 && remoteAction.height >= 48)
            val paragraph = checkNotNull(remoteAction.label.currentParagraph)
            assertEquals(1, paragraph.lineCount)
            assertFalse(paragraph.didExceedMaxLines)
            assertEquals(context.getString(R.string.message_view_show_remote_images_action), remoteAction.text.toString())
        }
        if (rtl) {
            assertEquals(2f, context.resources.configuration.fontScale, 0f)
            assertTrue("Date must stack below recipient details at ${width}px and 2×", date.top >= recipients.bottom)
            if (width == 320) {
                val label = recipients.findViewById<TextView>(R.id.recipient_names)
                assertEquals(0, checkNotNull(label.layout).getEllipsisCount(0))
            }
        } else {
            assertEquals("Date shares the recipient row at normal width", recipients.top, date.top)
            assertTrue(recipients.right <= date.left)
            assertTrue("Compact header removes a line of height", inlineHeight - content.height >= 48)
        }
        recordCompactHeader(content, "compact", mode)
        System.getProperty("emailGraphicsEvidenceDir")?.let { evidenceDirectory ->
            val destination = Paths.get(evidenceDirectory).toRealPath().resolve("reader-header-$mode.tsv")
            Files.writeString(destination, "layout\ttoolbar\theader\tsubject\tstar\tdate\trecipients\tbadge\timages\n" +
                "inline\t$inlineMetrics\ncompact\t${bounds(toolbar, header, subject, star, date, recipients, badge, pictures)}\n",
                StandardOpenOption.CREATE_NEW)
        }

        if (rtl && rows.isConsentInline) {
            // Keep the full-header evidence above. The actual reader scrolls its header below a fixed toolbar.
            val headerY = IntArray(2).also(header::getLocationInWindow)[1]
            val actionY = IntArray(2).also(remoteAction::getLocationInWindow)[1]
            content.removeView(header)
            val viewport = NonLockingScrollView(context).apply {
                isFillViewport = true
                addView(header, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            content.addView(viewport, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, actionY - headerY))
            layout()
            assertRemoteImageAccessibilityInViewport(remoteAction, viewport)
            recordCompactHeader(content, "compact-scrolled", mode)
        }
    }

    private fun assertRemoteImageAccessibilityInViewport(remoteAction: NativeXmlButton, viewport: NonLockingScrollView) {
        val fullBounds = Rect(0, 0, remoteAction.width, remoteAction.height)
        val page = viewport.parent as View
        viewport.scrollTo(0, 0)
        assertFalse("Offscreen action must not be exposed", remoteAction.mergedRowAccessibility.isNodePresent())
        assertFalse(remoteAction.isFocused)
        remoteAction.requestRectangleOnScreen(Rect(fullBounds), true)
        assertTrue("The idle action is visible before sampling its backdrop", remoteAction.mergedRowAccessibility.isNodePresent())
        val idlePixel = remoteOutlinePixel(page, remoteAction)
        viewport.scrollTo(0, 0)
        assertTrue("Remote-image action accepts keyboard focus", remoteAction.requestFocusFromTouch())
        remoteAction.requestRectangleOnScreen(Rect(fullBounds), true)
        assertTrue(remoteAction.isFocused && viewport.scrollY > 0)
        val visibleBounds = Rect()
        assertTrue(remoteAction.getLocalVisibleRect(visibleBounds))
        assertEquals("The complete remote-image action is visible", fullBounds, visibleBounds)
        val focusedPixel = remoteOutlinePixel(page, remoteAction)
        val contrast = ColorUtils.calculateContrast(focusedPixel, idlePixel)
        assertTrue("Keyboard focus stroke contrast on the composited page is $contrast", contrast >= 3.0)
        assertTrue(remoteAction.mergedRowAccessibility.isNodePresent())
        val node = checkNotNull(remoteAction.createAccessibilityNodeInfo())
        assertEquals("android.widget.Button", node.className.toString())
        assertTrue(node.isVisibleToUser && node.isScreenReaderFocusable)
        assertEquals(remoteAction.text.toString(), node.contentDescription.toString())
        assertTrue(node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
    }

    private fun assertPaperclipTint(label: TextView, expected: Int) {
        val icon = checkNotNull(label.compoundDrawablesRelative[0])
        val bounds = icon.bounds
        val bitmap = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.translate(-bounds.left.toFloat(), -bounds.top.toFloat())
            icon.draw(canvas)
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            assertTrue("Paperclip paints the theme's muted ink", expected in pixels)
        } finally {
            bitmap.recycle()
        }
    }

    private fun remoteOutlinePixel(page: View, action: NativeXmlButton): Int {
        val origin = IntArray(2).also(page::getLocationInWindow)
        val location = IntArray(2).also(action::getLocationInWindow)
        val x = location[0] - origin[0] + action.width / 2
        val y = location[1] - origin[1] + 1
        val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
        try {
            page.draw(Canvas(bitmap))
            return bitmap.getPixel(x, y)
        } finally {
            bitmap.recycle()
        }
    }

    private fun pixelsWithin(page: View, action: View): IntArray {
        val pageLocation = IntArray(2).also(page::getLocationInWindow)
        val actionLocation = IntArray(2).also(action::getLocationInWindow)
        val bitmap = Bitmap.createBitmap(action.width, action.height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.translate((pageLocation[0] - actionLocation[0]).toFloat(), (pageLocation[1] - actionLocation[1]).toFloat())
            page.draw(canvas)
            return IntArray(action.width * action.height).also {
                bitmap.getPixels(it, 0, action.width, 0, 0, action.width, action.height)
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun recordCompactHeader(view: View, layout: String, mode: String) {
        val configured = System.getProperty("emailGraphicsEvidenceDir") ?: return
        val target = Paths.get(configured)
        require(target.isAbsolute && Files.isDirectory(target))
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        try {
            view.draw(Canvas(bitmap))
            Files.newOutputStream(target.toRealPath().resolve("reader-header-$layout-$mode.png"),
                StandardOpenOption.CREATE_NEW).use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun slowInitialReaderShowsNativeProgressAtDeadlineDespiteHeaderArrival() = exercise {
        startReader()
        advance(250)
        callbacks.onMessageDataLoadFinished(localMessage)
        advance(249)
        assertNull(loadingIndicator())
        val before = animatorBounds()

        advance(1)

        val indicator = loadingIndicator()
        assertNotNull("Reader was still blank at the 500 ms loading deadline", indicator)
        assertTrue(checkNotNull(indicator).isShown)
        val node = checkNotNull(indicator.createAccessibilityNodeInfo())
        assertEquals("android.widget.ProgressBar", node.className.toString())
        assertEquals(before, animatorBounds())
        callbacks.onMessageDataLoadFailed()
        assertFalse(indicator.isShown)
    }

    @Test
    fun fastBodySettlesBeforeFeedbackIsInflated() = exercise {
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        advance(150)
        callbacks.onMessageViewInfoLoadFinished(decodedBody())
        advance(500)

        assertEquals(2, animator.displayedChild)
        assertSame(content, (animator.currentView as FrameLayout).getChildAt(0))
        assertNull(loadingIndicator())
        callbacks.setLoadingProgress(1, 4)
        advance(500)
        callbacks.setLoadingProgress(2, 4)
        assertEquals(2, animator.displayedChild)
        assertNull(top.findViewById<View>(R.id.message_progress_text))
    }

    @Test
    fun bodyNetworkFailureAndRetryKeepTheOwnedHeaderInPlace() = exercise {
        val header = bindOwnedFailureTestHeader()
        val subject = header.findViewById<TextView>(R.id.subject)
        val star = header.findViewById<View>(R.id.flagged)
        val participants = header.findViewById<View>(R.id.participants_container)
        val date = header.findViewById<TextView>(R.id.date)
        val sender = header.findViewById<TextView>(R.id.from)
        val recipients = header.findViewById<TextView>(R.id.recipient_names)
        val body = top.findViewById<View>(R.id.reader_body_slot)
        fun metadata() = listOf(subject, date, sender, recipients).map { it.text.toString() }
        fun bodyTop() = animatorBounds().let { body.top }
        val oldBodyTop = bodyTop()
        val oldMetadata = metadata()
        assertTrue(oldMetadata.all { it.isNotBlank() })
        assertTrue(header.isShown && star.isSelected && star.isClickable && participants.isClickable)

        callbacks.onDownloadErrorNetworkError()

        val pane = animator.currentView
        val retry = pane.findViewById<NativeXmlButton>(R.id.reader_load_failure_retry)
        val error = pane.findViewById<NativeXmlTextView>(R.id.reader_load_failure_message)
        assertEquals(host.getString(R.string.status_network_error), error.text.toString())
        assertTrue(header.isShown && star.isSelected)
        assertFalse(star.isClickable || star.isFocusable || participants.isClickable || participants.isFocusable)
        assertEquals(oldMetadata, metadata())
        assertEquals(oldBodyTop, bodyTop())
        assertNull(currentDecodedMessage())

        clickRetry(retry)

        assertEquals(0, animator.displayedChild)
        assertNull(pane.parent)
        assertTrue(header.isShown)
        assertFalse(star.isClickable)
        assertEquals(oldMetadata, metadata())
        assertEquals(oldBodyTop, bodyTop())
        callbacks.onMessageDataLoadFinished(localMessage)
        callbacks.onMessageViewInfoLoadFinished(decodedBody())
        assertTrue(header.isShown && star.isClickable)
        assertEquals(oldMetadata, metadata())
        assertEquals(oldBodyTop, bodyTop())
        assertEquals(2, animator.displayedChild)
    }

    @Test
    fun missingRemoteMessageDoesNotRetainItsPreviouslyBoundHeader() = exercise {
        val header = bindOwnedFailureTestHeader()

        callbacks.onDownloadErrorMessageNotFound()

        assertEquals(View.GONE, header.visibility)
        val error = animator.currentView.findViewById<NativeXmlTextView>(R.id.reader_load_failure_message)
        assertEquals(host.getString(R.string.status_invalid_id_error), error.text.toString())
    }

    @Test
    fun deselectingFailedReaderRetiresHeaderAndDisarmsItsRetry() = exercise {
        val header = bindOwnedFailureTestHeader()
        callbacks.onDownloadErrorNetworkError()
        assertTrue(header.isShown)
        val retry = animator.currentView.findViewById<NativeXmlButton>(R.id.reader_load_failure_retry)

        deselect()
        retry.performClick()

        assertEquals(View.GONE, header.visibility)
        verifyNoAttachedReaderRetry()
    }

    @Test
    fun accountReplacementRetiresFailedHeaderWithoutWaitingForRetry() = exercise {
        val header = bindOwnedFailureTestHeader()
        callbacks.onDownloadErrorNetworkError()
        assertTrue(header.isShown)
        val retry = animator.currentView.findViewById<NativeXmlButton>(R.id.reader_load_failure_retry)

        val replacement = account.copy(email = "different@example.invalid")
        publishFailureTestAccount(replacement)
        advance(16)

        assertEquals(View.GONE, header.visibility)
        assertNull(currentDecodedMessage())
        verifyNoAttachedReaderRetry()
        assertTrue(retry.performClick())
        verifyUnavailableAccountRetry()
        assertEquals(View.GONE, header.visibility)
    }

    @Test
    fun firstUnavailableAccountPublicationRetiresHeaderAndItsObserver() = exercise {
        val header = bindOwnedFailureTestHeader()
        // The immediate account lookup can succeed just before the first observed removal.
        publishFailureTestAccount(null, updateLookup = false)
        callbacks.onDownloadErrorNetworkError()
        advance(16)

        assertEquals(View.GONE, header.visibility)
        assertEquals(0, failedHeaderAccountSubscriberCount())
        verifyNoAttachedReaderRetry()
    }

    @Test
    fun initialDecodeFailureRetainsOnlyItsOwnCurrentEnvelope() = exercise {
        val header = bindOwnedFailureTestHeader()
        val before = animatorBounds()

        callbacks.onMessageViewInfoLoadFailed(MessageViewInfo.createWithErrorState(localMessage, false))

        assertTrue(header.isShown)
        assertEquals(before, animatorBounds())
        assertNotNull(animator.currentView.findViewById<View>(R.id.reader_load_failure_retry))
    }

    @Test
    fun failureForDifferentDecodedEnvelopeDoesNotPreserveCurrentHeader() = exercise {
        val header = bindOwnedFailureTestHeader()

        val other = mock<LocalMessage> { on { subject }.thenReturn("Other envelope") }
        callbacks.onMessageViewInfoLoadFailed(MessageViewInfo.createWithErrorState(other, false))

        assertEquals(View.GONE, header.visibility)
        assertNotNull(animator.currentView.findViewById<View>(R.id.reader_load_failure_retry))
    }

    @Test
    fun retryAfterFailureStartsANewDelayAndDeselectStopsFeedback() = exercise {
        startReader()
        advance(300)
        callbacks.onDownloadErrorNetworkError()
        val errorPane = animator.currentView
        val retry = errorPane.findViewById<NativeXmlButton>(R.id.reader_load_failure_retry)
        advance(500)
        assertSame(errorPane, animator.currentView)
        assertNull(loadingIndicator())

        clickRetry(retry)
        advance(499)
        assertNull(loadingIndicator())
        advance(1)
        val indicator = loadingIndicator()
        assertNotNull("Retry was still blank at its new 500 ms deadline", indicator)
        assertTrue(checkNotNull(indicator).isShown)

        deselect()
        advance(500)
        assertFalse(indicator.isShown)
    }

    @Test
    fun initialDecodeFailureOffersRetryAndRecoveredBodyStaysVisible() = exercise {
        top.renderPlainFormat = false
        startReader()
        advance(250)
        callbacks.onMessageDataLoadFinished(localMessage)
        advance(250)
        val indicator = checkNotNull(loadingIndicator())
        assertTrue(indicator.isShown)

        callbacks.onMessageViewInfoLoadFailed(MessageViewInfo.createWithErrorState(localMessage, false))

        val failurePane = animator.currentView
        val retry = failurePane.findViewById<NativeXmlButton>(R.id.reader_load_failure_retry)
        assertNotNull("An initial decode failure must offer Retry, displayed child=${animator.displayedChild}", retry)
        val reason = failurePane.findViewById<NativeXmlTextView>(R.id.reader_load_failure_message)
        assertEquals(host.getString(R.string.status_loading_error), reason.text.toString())
        assertFalse(indicator.isShown)
        advance(600)
        assertSame(failurePane, animator.currentView)
        assertTrue(checkNotNull(retry).isShown && retry.isEnabled)

        clickRetry(retry)
        assertEquals(0, animator.displayedChild)
        assertNull(failurePane.parent)
        callbacks.onMessageDataLoadFinished(localMessage)
        callbacks.onMessageViewInfoLoadFinished(decodedBody())
        advance(600)

        assertEquals(2, animator.displayedChild)
        assertSame(content, (animator.currentView as FrameLayout).getChildAt(0))
        verify(webView).display(eq("<p>Body</p>"), isNull(), any(), any(), any())
        assertFalse(indicator.isShown)
        assertFalse(top.canShowLoadingProgress())
        verifySingleReaderStart()
    }

    @Test
    fun successfulMetadataOnlyResultShowsNoTextWithoutRetry() = exercise {
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        callbacks.onMessageViewInfoLoadFinished(MessageViewInfo.createForMetadataOnly(localMessage, false))

        assertEquals(2, animator.displayedChild)
        assertSame(content, (animator.currentView as FrameLayout).getChildAt(0))
        assertNull(top.findViewById<View>(R.id.reader_load_failure_retry))
        val noText = host.getString(R.string.webview_empty_message)
        verify(webView).display(argThat { contains(noText) }, isNull(), any(), any(), any())
    }

    @Test
    fun plainTextExtractionFailureKeepsPreviouslyReadableHtmlAndSelectedMessage() = exercise {
        top.renderPlainFormat = false
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        val readable = decodedBody()
        callbacks.onMessageViewInfoLoadFinished(readable)
        val body = animator.currentView as FrameLayout
        assertEquals(2, animator.displayedChild)
        assertSame(content, body.getChildAt(0))
        verify(webView).display(eq("<p>Body</p>"), isNull(), any(), any(), any())

        selectReaderMenuItem(R.id.set_format_plain)
        assertTrue(top.renderPlainFormat)
        verifyPlainTextRequested()
        assertSame(content, body.getChildAt(0))
        callbacks.onMessageViewInfoLoadFailed(MessageViewInfo.createWithErrorState(localMessage, false))

        assertEquals(2, animator.displayedChild)
        assertSame("The readable HTML view should survive failed plain-text extraction", content, body.getChildAt(0))
        assertSame(readable, currentDecodedMessage())
        assertFalse(top.renderPlainFormat)
        assertNull(top.findViewById<View>(R.id.reader_load_failure_retry))
        verifySingleReaderStart()
    }

    @Test
    fun plainTextRetryCanSucceedAndSwitchBackToHtml() = exercise {
        top.renderPlainFormat = false
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        callbacks.onMessageViewInfoLoadFinished(decodedBody())
        selectReaderMenuItem(R.id.set_format_plain)
        callbacks.onMessageViewInfoLoadFailed(MessageViewInfo.createWithErrorState(localMessage, false))
        assertEquals(host.getString(R.string.status_loading_error), ShadowToast.getTextOfLatestToast())
        assertFalse(top.renderPlainFormat)
        admitPlainTextRetry()

        selectReaderMenuItem(R.id.set_format_plain)
        verifyPlainTextRetryRequested()
        val plain = "<pre>Synthetic plain representation</pre>"
        val decoded = decodedBody(plain = plain)
        callbacks.onMessageViewInfoLoadFinished(decoded)

        assertSame(decoded, currentDecodedMessage())
        assertTrue(top.renderPlainFormat)
        verify(currentBodyRenderer()).display(argThat { contains(plain) }, isNull(), any(), any(), any())
        selectReaderMenuItem(R.id.set_format_html)
        assertFalse(top.renderPlainFormat)
        verify(currentBodyRenderer()).display(eq("<p>Body</p>"), isNull(), any(), any(), any())
        verifySingleReaderStart()
    }

    @Test
    fun switchingBackToHtmlWhilePlainTextIsPendingIgnoresLateFailure() = exercise {
        top.renderPlainFormat = false
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        val readable = decodedBody()
        callbacks.onMessageViewInfoLoadFinished(readable)
        val body = animator.currentView as FrameLayout
        val toastCount = ShadowToast.shownToastCount()

        selectReaderMenuItem(R.id.set_format_plain)
        assertTrue(top.renderPlainFormat)
        selectReaderMenuItem(R.id.set_format_html)
        assertSame(content, body.getChildAt(0))
        callbacks.onMessageViewInfoLoadFailed(MessageViewInfo.createWithErrorState(localMessage, false))

        assertSame(content, body.getChildAt(0))
        assertSame(readable, currentDecodedMessage())
        assertFalse(top.renderPlainFormat)
        assertEquals(toastCount, ShadowToast.shownToastCount())
        verifySingleReaderStart()
    }

    @Test
    fun cryptoNumericProgressCanTakeOverAtFiveHundredMilliseconds() = exercise {
        assertNull(top.findViewById<View>(R.id.message_progress_text))
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        callbacks.setLoadingProgress(1, 4)
        advance(499)
        callbacks.setLoadingProgress(2, 4)
        assertEquals(0, animator.displayedChild)
        assertNull(top.findViewById<View>(R.id.message_progress_text))
        advance(1)

        callbacks.setLoadingProgress(3, 4)

        assertEquals(1, animator.displayedChild)
        val progressLabel = checkNotNull(top.findViewById<TextView>(R.id.message_progress_text))
        assertTrue(progressLabel.isShown)
        assertEquals(progressLabel.text.toString(), progressLabel.createAccessibilityNodeInfo().text?.toString())
        assertEquals(host.getString(R.string.message_progress_text), progressLabel.text.toString())
        callbacks.setLoadingProgress(4, 4)
        assertSame(progressLabel, top.findViewById(R.id.message_progress_text))
        assertSame(animator.getChildAt(1), progressLabel.parent)
        val labelLayout = progressLabel.layoutParams as android.widget.RelativeLayout.LayoutParams
        assertEquals(R.id.message_progress, labelLayout.getRule(android.widget.RelativeLayout.BELOW))
        assertFalse(loadingIndicator()?.isShown == true)
    }

    @Test
    fun pauseSnapsVisibleNumericProgressAndRetainsReportedFraction() = exercise {
        startReader()
        advance(500)
        callbacks.setLoadingProgress(0, 4)
        animatorBounds()
        val slot = top.findViewById<FrameLayout>(R.id.message_progress)
        assertEquals(1, animator.displayedChild)
        assertTrue(slot.isShown)

        fun progressPixels(): IntArray {
            val bitmap = Bitmap.createBitmap(slot.width, slot.height, Bitmap.Config.ARGB_8888)
            return try {
                slot.draw(Canvas(bitmap))
                IntArray(slot.width * slot.height).also {
                    bitmap.getPixels(it, 0, slot.width, 0, 0, slot.width, slot.height)
                }
            } finally {
                bitmap.recycle()
            }
        }
        fun progressFraction(): Float {
            val range = slot.descendants.mapNotNull { it.createAccessibilityNodeInfo()?.rangeInfo }.single()
            return (range.current - range.min) / (range.max - range.min)
        }

        assertEquals(0f, progressFraction(), 0f)
        val zero = progressPixels()
        callbacks.setLoadingProgress(3, 4)
        assertEquals(0.75f, progressFraction(), 0f)
        assertTrue("The active fill should still be waiting for a frame", zero.contentEquals(progressPixels()))

        pauseReader()
        assertTrue("The paused view should stay attached and visible", top.isAttachedToWindow && slot.isShown)
        assertEquals(0.75f, progressFraction(), 0f)
        val paused = progressPixels()
        assertFalse("Pause should render the reported fraction without waiting for a frame", zero.contentEquals(paused))

        callbacks.setLoadingProgress(4, 4)
        var frameDelivered = false
        Choreographer.getInstance().postFrameCallback { frameDelivered = true }
        advance(48)
        assertTrue(frameDelivered)
        assertEquals(1, animator.displayedChild)
        assertEquals(0.75f, progressFraction(), 0f)
        assertTrue("The displayed fill should remain stable across paused frames", paused.contentEquals(progressPixels()))
    }

    @Test
    fun replacementHeaderAfterNumericProgressResumesElapsedLoadingFeedback() = exercise {
        startReader()
        val cover = top.findViewById<View>(R.id.reader_pending_body_cover)
        top.presentPendingBody()
        assertTrue(cover.isShown)
        callbacks.onMessageDataLoadFinished(localMessage)
        callbacks.setLoadingProgress(1, 4)
        advance(500)
        callbacks.setLoadingProgress(2, 4)
        assertEquals("Numeric progress should take over first", 1, animator.displayedChild)
        assertFalse("The cover must yield to native progress", cover.isShown)
        assertFalse(loadingIndicator()?.isShown == true)

        val replacement = mock<LocalMessage> {
            on { subject }.thenReturn("Replacement synthetic subject")
        }
        val indicator = checkNotNull(loadingIndicator())
        val originalDeadline = checkNotNull(ReflectionHelpers.getField<Long?>(top, "loadingFeedbackDeadline"))
        callbacks.onMessageDataLoadFinished(replacement)
        assertEquals(0, animator.displayedChild)
        assertEquals(originalDeadline, ReflectionHelpers.getField<Long?>(top, "loadingFeedbackDeadline"))

        // The child switch requests a traversal. The posted reveal runs after the delivered frame.
        var frameUptime: Long? = null
        Choreographer.getInstance().postFrameCallback { frameUptime = SystemClock.uptimeMillis() }
        advance(ShadowChoreographer.getFrameDelay().toMillis())
        val deliveredFrame = checkNotNull(frameUptime) { "The host did not deliver a frame after the replacement header" }
        assertTrue("The frame must follow the original deadline by at most 32 ms", deliveredFrame - originalDeadline in 0L..32L)
        assertSame(indicator, loadingIndicator())
        assertFalse("The existing spinner is unobscured", cover.isShown)
        assertTrue("The replacement header should restore the indicator after the delivered frame", indicator.isShown)
    }

    @Test
    @Config(sdk = [28, 35])
    fun zeroHeightWindowForProvenPlainTextWaitsForItsBodyBeforePreparingNeighbors() = exercise {
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        val prose = decodedBody(plain = "<pre>Readable prose</pre>")
        ReflectionHelpers.setField(prose, "emptyBodyEvidence", app.smallthings.email.compat.html.cleaner.ReaderEmptyBody.VISIBLE_PLAIN_TEXT)
        callbacks.onMessageViewInfoLoadFinished(prose)
        checkNotNull(content.onEmptyWindowFrame).invoke()
        assertFalse(ReflectionHelpers.getField<Boolean>(reader, "emptyWindowPresented"))
        assertFalse(reader.bodyPresented)
        checkNotNull(content.onBodyDrawn).invoke()
        assertTrue(reader.bodyPresented)
    }

    @Test
    @Config(sdk = [28, 35])
    fun emptyWindowWithoutProseEvidenceKeepsItsNeighborPreparation() = exercise {
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        callbacks.onMessageViewInfoLoadFinished(decodedBody(html = "<img src='https://fixture.invalid/image'>"))
        checkNotNull(content.onEmptyWindowFrame).invoke()
        assertTrue(ReflectionHelpers.getField<Boolean>(reader, "emptyWindowPresented"))
        assertFalse(reader.bodyPresented)
    }

    @Test
    fun fullBodyLeavesConditionalReaderActionsUninflated() = exercise {
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        callbacks.onMessageViewInfoLoadFinished(decodedBody())
        assertNull(top.findViewById<View>(R.id.download_remainder))
        assertNull(top.findViewById<View>(R.id.show_pictures))
    }

    @Test
    fun partialBodyPublishesRetainedDownloadActionWithCurrentListener() = exercise(focusWindow = true) {
        var earlyClicks = 0
        var currentClicks = 0
        top.setOnDownloadButtonClickListener { earlyClicks++ }
        top.setOnDownloadButtonClickListener { currentClicks++ }
        assertNull(top.findViewById<View>(R.id.download_remainder))
        openPartialHtml()
        val download = top.findViewById<NativeXmlButton>(R.id.download_remainder)
        prepareAction(download)
        assertEquals(host.getString(R.string.message_view_download_remainder), download.text.toString())
        assertTrue(download.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(0, earlyClicks)
        assertEquals(1, currentClicks)

        top.disableDownloadButton()
        assertFalse(download.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        callbacks.onMessageViewInfoLoadFinished(decodedBody())
        assertFalse(download.isShown)
        assertFalse(download.mergedRowAccessibility.isNodePresent())
        top.setOnDownloadButtonClickListener { earlyClicks++ }
        callbacks.onMessageViewInfoLoadFinished(decodedBody(incomplete = true))
        assertSame(download, top.findViewById<View>(R.id.download_remainder))
        prepareAction(download)
        assertTrue(download.isEnabled)
        assertTrue(host.window.decorView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
        assertTrue(host.window.decorView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)))
        assertEquals(1, earlyClicks)
        assertEquals(1, currentClicks)
    }

    @Test
    fun visibleCompactImageActionHasOneAccessibleOwnerAndRetiresAfterActivation() = exercise(focusWindow = true) {
        val flushAccount = queueFooterAccountLookup()
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        // The test Host has no fullscreen toolbar. Apply compact placement after its real header callback.
        top.setCompactActions(true)
        top.resumeReaderPresentation()
        callbacks.onMessageViewInfoLoadFinished(decodedBody(html = "<img src='https://fixture.invalid/access.png'>"))
        advance(32)
        val active = top.findViewById<NativeXmlButton>(R.id.reader_footer_images)
        assertTrue(active.isShown && active.isEnabled)
        assertTrue(active.requestFocusFromTouch())
        val node = checkNotNull(active.createAccessibilityNodeInfo())
        assertEquals("android.widget.Button", node.className.toString())
        assertEquals(host.getString(R.string.message_view_show_remote_images_action), node.contentDescription.toString())
        assertTrue(node.isVisibleToUser && node.isScreenReaderFocusable)
        assertTrue(node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
        assertFalse(top.findViewById<NativeXmlButton>(R.id.reader_footer_forward).mergedRowAccessibility.isNodePresent())
        assertNull(top.imageConsentMenuOwner())
        assertTrue(active.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        flushAccount()
        verify(currentBodyRenderer()).showPictures()
        assertFalse(active.isAttachedToWindow || active.mergedRowAccessibility.isNodePresent())
        assertFalse(active.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        verify(currentBodyRenderer(), times(1)).showPictures()
    }

    @Test
    fun blockedImagePublishesActionOnDemandAndRetainsConsentAcrossBodyRebind() = exercise(focusWindow = true) {
        startReader()
        top.renderPlainFormat = false
        callbacks.onMessageDataLoadFinished(localMessage)
        callbacks.onMessageViewInfoLoadFinished(decodedBody())
        assertNull(top.findViewById<View>(R.id.show_pictures))
        val header = top.findViewById<MessageHeader>(R.id.header_container)
        header.visibility = View.VISIBLE
        header.bindAccountIndicator(account, true)
        val remote = decodedBody(html = "<img src=\"https://example.invalid/image.png\">")
        callbacks.onMessageViewInfoLoadFinished(remote)
        val pictures = top.findViewById<NativeXmlButton>(R.id.show_pictures)
        prepareAction(pictures)
        assertSame(header.findViewById<View>(R.id.extra_header_container), pictures.parent)
        assertEquals(host.getString(R.string.message_view_show_remote_images_action), pictures.text.toString())
        verify(currentBodyRenderer(), never()).showPictures()
        assertTrue(pictures.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        verify(currentBodyRenderer()).showPictures()
        assertFalse(pictures.isShown)
        assertFalse(pictures.mergedRowAccessibility.isNodePresent())

        callbacks.onMessageViewInfoLoadFinished(decodedBody(html = "<img src=\"https://example.invalid/second.png\">"))
        assertSame(pictures, top.findViewById<View>(R.id.show_pictures))
        verify(currentBodyRenderer()).display(any(), anyOrNull(), any(), eq(true), any())
        assertFalse(pictures.isShown)
        assertNull(top.findViewById<View>(R.id.download_remainder))
    }

    private fun Session.prepareAction(button: NativeXmlButton) {
        val windowManager = host.windowManager
        val bounds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.currentWindowMetrics.bounds
        } else {
            @Suppress("DEPRECATION")
            Rect().also(windowManager.defaultDisplay::getRectSize)
        }
        assertTrue("The host window needs nonempty bounds", bounds.width() > 0 && bounds.height() > 0)
        host.window.decorView.apply {
            measure(View.MeasureSpec.makeMeasureSpec(bounds.width(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(bounds.height(), View.MeasureSpec.EXACTLY))
            layout(0, 0, measuredWidth, measuredHeight)
        }
        assertTrue(button.isShown && button.hasWindowFocus())
        assertTrue("Visible action needs layout bounds", button.width > 0 && button.height > 0)
        assertTrue("Enabled action must be keyboard-focusable", button.isEnabled && button.isFocusable)
        assertTrue("Leave touch mode and focus the actual action", button.requestFocusFromTouch())
        assertSame(button, host.window.decorView.findFocus())
        if (!button.mergedRowAccessibility.isNodePresent()) {
            val frame = Rect().also(button::getWindowVisibleDisplayFrame)
            val chain = generateSequence<View>(button) { it.parent as? View }.joinToString("\n") { view ->
                val visibleRect = Rect()
                val visible = view.getGlobalVisibleRect(visibleRect)
                val screen = IntArray(2).also(view::getLocationOnScreen)
                val group = view as? android.view.ViewGroup
                "${view.javaClass.simpleName}#${view.id} " +
                    "layout=${Rect(view.left, view.top, view.right, view.bottom)} measured=${view.measuredWidth}x${view.measuredHeight} " +
                    "screen=${screen.contentToString()} globalVisible=$visible:$visibleRect " +
                    "visibility=${view.visibility} window=${view.windowVisibility} shown=${view.isShown} " +
                    "attached=${view.isAttachedToWindow} laidOut=${view.isLaidOut} requested=${view.isLayoutRequested} " +
                    "alpha=${view.alpha} transitionAlpha=${view.transitionAlpha} " +
                    "translation=(${view.translationX},${view.translationY}) scroll=(${view.scrollX},${view.scrollY}) " +
                    "clipBounds=${view.clipBounds} clipChildren=${group?.clipChildren} clipToPadding=${group?.clipToPadding}"
            }
            org.junit.Assert.fail("Focused native reader action is missing its merged node. Window frame=$frame\n$chain")
        }
    }

    @Test
    fun partialPlainTextFailureKeepsReadableHtmlAndDownloadAvailable() = exercise {
        val readable = openPartialHtml()
        val download = top.findViewById<View>(R.id.download_remainder)
        assertTrue(download.isShown && download.isEnabled)

        failPartialPlainTextExtraction()

        assertSamePartialBody(readable)
        assertTrue(download.isShown && download.isEnabled)
        assertNull(top.findViewById<View>(R.id.reader_load_failure_message))
        assertFalse("The failed conversion should leave HTML selected", top.renderPlainFormat)
        verifySingleReaderStart()
    }

    @Test
    fun partialPlainTextFailureDoesNotFinishPendingRemainderDownload() = exercise {
        val readable = openPartialHtml()
        val download = top.findViewById<View>(R.id.download_remainder)
        downloadRemainder()
        assertFalse(download.isEnabled)

        failPartialPlainTextExtraction()

        assertSamePartialBody(readable)
        assertFalse("Only a remainder result may reenable the Download button", download.isEnabled)
        assertNull(top.findViewById<View>(R.id.reader_load_failure_message))
        callbacks.onDownloadErrorNetworkError()
        assertSamePartialBody(readable)
        assertInlineRemainderError(R.string.status_network_error)
        assertTrue(download.isShown && download.isEnabled)
        assertFalse("A failed format conversion should not leave the reader in plain-text mode", top.renderPlainFormat)
        verifySingleRemainderDownload()
        verifySingleReaderStart()
    }

    @Test
    fun partialPlainTextFailureKeepsExistingInlineRemainderError() = exercise {
        val readable = openPartialHtml()
        downloadRemainder()
        callbacks.onDownloadErrorNetworkError()
        val existingError = assertInlineRemainderError(R.string.status_network_error)

        failPartialPlainTextExtraction()

        assertSamePartialBody(readable)
        assertSame(existingError, assertInlineRemainderError(R.string.status_network_error))
        val download = top.findViewById<View>(R.id.download_remainder)
        assertTrue(download.isShown && download.isEnabled)
        assertFalse("The previous network error should not swallow format recovery", top.renderPlainFormat)
        verifySingleRemainderDownload()
        verifySingleReaderStart()
    }

    @Test
    fun replacementDecodeFailureOwnsRemainderAndRetiresPendingPlainText() = exercise {
        val readable = openPartialHtml()
        downloadRemainder()
        selectReaderMenuItem(R.id.set_format_plain)
        assertTrue(top.renderPlainFormat)
        verifyPlainTextRequested()
        val toastCount = ShadowToast.shownToastCount()

        val replacement = mock<LocalMessage> {
            on { subject }.thenReturn("Synthetic full replacement")
        }
        callbacks.onMessageDataLoadFinished(replacement)
        assertSamePartialBody(readable)
        callbacks.onMessageViewInfoLoadFailed(MessageViewInfo.createWithErrorState(replacement, false))

        assertSamePartialBody(readable)
        val error = assertInlineRemainderError(R.string.status_loading_error)
        val download = top.findViewById<View>(R.id.download_remainder)
        assertTrue(download.isShown && download.isEnabled)
        assertFalse(top.renderPlainFormat)
        assertEquals("The replacement's inline error owns this failure", toastCount, ShadowToast.shownToastCount())

        disallowPlainTextForReplacedSource()
        selectReaderMenuItem(R.id.set_format_plain)
        assertSamePartialBody(readable)
        assertSame(error, assertInlineRemainderError(R.string.status_loading_error))
        assertTrue(download.isEnabled)
        assertFalse(top.renderPlainFormat)
        assertEquals(toastCount + 1, ShadowToast.shownToastCount())
        verifyPlainTextRequested()
        verifySingleRemainderDownload()
        verifySingleReaderStart()
    }

    @Test
    fun successfulPartialPlainTextConversionKeepsRemainderDownloadPending() = exercise {
        openPartialHtml()
        val download = top.findViewById<View>(R.id.download_remainder)
        downloadRemainder()
        selectReaderMenuItem(R.id.set_format_plain)
        assertTrue(top.renderPlainFormat)
        verifyPlainTextRequested()
        val plain = "<pre>Synthetic partial plain representation</pre>"
        val converted = decodedBody(incomplete = true, plain = plain)

        callbacks.onMessageViewInfoLoadFinished(converted)

        assertEquals(2, animator.displayedChild)
        val plainContent = checkNotNull((animator.currentView as FrameLayout).getChildAt(0))
        assertSame(converted, currentDecodedMessage())
        verify(currentBodyRenderer()).display(argThat { contains(plain) }, isNull(), any(), any(), any())
        assertFalse(download.isEnabled)
        assertNull(top.findViewById<View>(R.id.reader_load_failure_message))
        callbacks.onDownloadErrorNetworkError()
        assertSame(plainContent, (animator.currentView as FrameLayout).getChildAt(0))
        assertSame(converted, currentDecodedMessage())
        assertTrue(top.renderPlainFormat)
        assertInlineRemainderError(R.string.status_network_error)
        assertTrue(download.isShown && download.isEnabled)
        verifySingleRemainderDownload()
        verifySingleReaderStart()
    }

    @Test
    fun remainderLocalReadFailureRetiresPendingPlainTextWithoutAnExtraNotice() = exercise {
        val readable = openPartialHtml()
        downloadRemainder()
        selectReaderMenuItem(R.id.set_format_plain)
        assertTrue(top.renderPlainFormat)
        verifyPlainTextRequested()
        val toastCount = ShadowToast.shownToastCount()

        callbacks.onMessageDataLoadFailed()

        assertSamePartialBody(readable)
        assertInlineRemainderError(R.string.status_loading_error)
        val download = top.findViewById<View>(R.id.download_remainder)
        assertTrue(download.isShown && download.isEnabled)
        assertFalse(top.renderPlainFormat)
        assertEquals(toastCount, ShadowToast.shownToastCount())
        verifySingleRemainderDownload()
        verifySingleReaderStart()
    }

    private fun Session.openPartialHtml(): MessageViewInfo {
        top.renderPlainFormat = false
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        val readable = decodedBody(incomplete = true)
        callbacks.onMessageViewInfoLoadFinished(readable)
        assertSamePartialBody(readable)
        val commit = argumentCaptor<org.smallthingz.blitz.MessageBodyView.RenderListener>()
        verify(webView).display(eq("<p>Body</p>"), isNull(), any(), any(), commit.capture())
        assertNotNull(commit.singleValue)
        return readable
    }

    private fun Session.failPartialPlainTextExtraction() {
        selectReaderMenuItem(R.id.set_format_plain)
        assertTrue(top.renderPlainFormat)
        verifyPlainTextRequested()
        callbacks.onMessageViewInfoLoadFailed(MessageViewInfo.createWithErrorState(localMessage, true))
    }

    private fun Session.assertSamePartialBody(readable: MessageViewInfo) {
        assertEquals(2, animator.displayedChild)
        assertSame("The same previously readable HTML body should remain mounted",
            content, (animator.currentView as FrameLayout).getChildAt(0))
        assertSame(readable, currentDecodedMessage())
    }

    private fun Session.assertInlineRemainderError(reason: Int): NativeXmlTextView {
        val error = checkNotNull(top.findViewById<NativeXmlTextView>(R.id.reader_load_failure_message))
        assertEquals(host.getString(reason), error.text.toString())
        assertTrue(error.isShown)
        assertEquals(View.GONE, top.findViewById<View>(R.id.reader_load_failure_retry).visibility)
        return error
    }

    @Test
    @Config(sdk = [28, 35])
    fun remainderFailureLaysOutBelowReadableBodyUntilRetry() = exercise {
        val readable = openPartialHtml()
        downloadRemainder()
        callbacks.onDownloadErrorNetworkError()

        val error = assertInlineRemainderError(R.string.status_network_error)
        val pane = error.parent as View
        val slot = top.findViewById<View>(R.id.reader_body_slot)
        top.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
        top.layout(0, 0, top.measuredWidth, top.measuredHeight)
        fun bounds(view: View) = Rect(0, 0, view.width, view.height).also {
            top.offsetDescendantRectToMyCoords(view, it)
        }
        val bodyBounds = bounds(slot)
        val statusBounds = bounds(pane)
        assertTrue(bodyBounds.height() > 0 && statusBounds.height() > 0)
        assertTrue("Remainder error $statusBounds overlaps partial body $bodyBounds",
            statusBounds.top >= bodyBounds.bottom)
        val column = slot.parent as ViewGroup
        assertSame(column, pane.parent)
        assertEquals(column.indexOfChild(slot) + 1, column.indexOfChild(pane))
        assertSamePartialBody(readable)

        ReflectionHelpers.callInstanceMethod<Unit>(reader, "onDownloadButtonClicked")
        verifyRetriedRemainderDownload()
        assertNull(pane.parent)
        assertSamePartialBody(readable)
    }

    @Test
    @Config(sdk = [28, 35])
    fun visibleRemainderRetryRoutesKeyboardAndAccessibilityToTheCurrentReader() = exercise(focusWindow = true) {
        bindActualReaderViewEvents()
        val readable = openPartialHtml()
        val action = top.findViewById<NativeXmlButton>(R.id.download_remainder)
        prepareAction(action)
        assertTrue(action.getGlobalVisibleRect(Rect()))
        assertTrue(host.window.decorView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
        assertTrue(host.window.decorView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)))
        verifySingleRemainderDownload()
        assertFalse(action.isEnabled)

        callbacks.onDownloadErrorNetworkError()
        val error = assertInlineRemainderError(R.string.status_network_error)
        val pane = error.parent as View
        assertSamePartialBody(readable)
        prepareAction(action)
        assertTrue(action.getGlobalVisibleRect(Rect()))
        val node = checkNotNull(action.createAccessibilityNodeInfo())
        assertTrue(node.isVisibleToUser)
        assertTrue(node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
        assertEquals(host.getString(R.string.message_view_download_remainder), node.contentDescription.toString())
        assertTrue(action.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        verifyRetriedRemainderDownload()
        assertNull(pane.parent)
        assertSamePartialBody(readable)
        assertFalse(action.isEnabled)
        assertFalse(action.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        verifyRetriedRemainderDownload()
    }

    @Test
    fun remainderProgressKeepsPreviouslyReadableBodyVisible() = exercise {
        startReader()
        callbacks.onMessageDataLoadFinished(localMessage)
        callbacks.onMessageViewInfoLoadFinished(decodedBody(incomplete = true))
        downloadRemainder()
        callbacks.setLoadingProgress(1, 4)
        advance(600)
        callbacks.setLoadingProgress(2, 4)

        assertEquals(2, animator.displayedChild)
        assertSame(content, (animator.currentView as FrameLayout).getChildAt(0))
        assertNull(loadingIndicator())
    }

    @Test
    @Config(sdk = [28, 35])
    fun releasingEmptyContentPreservesTheLaidOutFrameBeforeRendererAdoption() = exercise {
        val frame = top.findViewById<FrameLayout>(R.id.message_container)
        assertEquals(0, frame.childCount)
        val exact = View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY)
        frame.measure(exact, exact)
        frame.layout(0, 0, 160, 160)
        assertFalse(frame.isLayoutRequested)

        top.releaseMessageContent()

        assertFalse(frame.isLayoutRequested)
    }

    @Test
    fun detachedOrReleasedLoadingViewDoesNotCreateIndicatorAfterDeadline() = exercise {
        startReader()
        advance(250)
        host.setContentView(FrameLayout(host))
        advance(500)
        assertFalse(top.isAttachedToWindow)
        assertNull(loadingIndicator())

        top.releaseMessageContent()
        host.setContentView(top)
        advance(500)
        assertTrue(top.isAttachedToWindow)
        assertNull(loadingIndicator())
    }

    @Test
    fun pausedAndReselectedReaderResumesSpinnerAtOriginalDeadline() = exercise {
        startReader()
        advance(250)
        pauseReader()
        advance(350)
        assertTrue(top.isAttachedToWindow)
        assertNull(loadingIndicator())

        callbacks.onMessageDataLoadFinished(localMessage)
        callbacks.setLoadingProgress(1, 4)
        advance(1)
        assertEquals(0, animator.displayedChild)
        assertNull(loadingIndicator())

        resumeReader()
        advance(1)
        val indicator = checkNotNull(loadingIndicator())
        assertTrue("Resume should use the already elapsed deadline", indicator.isShown)

        pauseReader()
        assertFalse(indicator.isShown)
        callbacks.setLoadingProgress(2, 4)
        advance(50)
        assertEquals(0, animator.displayedChild)
        assertFalse(indicator.isShown)

        reselectReader()
        advance(1)
        assertSame(indicator, loadingIndicator())
        assertTrue("Reselection should show the retained indicator without a new delay", indicator.isShown)
        verifySingleReaderStart()
    }

    @Test
    fun selectedLoadFailureReleasesOnlyTheMatchingPressedLease() = exercise {
        startReader()
        val parent = MessageViewContainerFragment.newInstance(reference, isShowAccountIndicator = false)
        ReflectionHelpers.setField(parent, "messageReference", reference)
        val previous = reader.parentFragment
        ReflectionHelpers.setField(reader, "mParentFragment", parent)
        try {
            val other = mock<PressedReaderDocument>()
            whenever(other.reference).thenReturn(MessageReference(reference.accountId, reference.folderId, "different"))
            parent.holdPressedRenderer(other)
            callbacks.onMessageDataLoadFailed()
            verify(other, never()).close()
            assertSame(other, parent.pressedRenderer)
            val matching = mock<PressedReaderDocument>()
            whenever(matching.reference).thenReturn(reference)
            parent.holdPressedRenderer(matching)
            callbacks.onMessageDataLoadFailed()
            verify(matching).close()
            assertNull(parent.pressedRenderer)
        } finally {
            parent.releasePressedRenderer()
            ReflectionHelpers.setField(reader, "mParentFragment", previous)
        }
    }

    private fun exercise(
        focusWindow: Boolean = false,
        withRetainedPages: Boolean = false,
        contactRepository: ContactRepository? = null,
        showPictures: ShowPictures = ShowPictures.NEVER,
        isFinishedSetup: Boolean = false,
        useStartupAccounts: Boolean = false,
        activityClass: Class<out Host> = Host::class.java,
        testBody: Session.() -> Unit,
    ) {
        val loader = mock<MessageLoaderHelper>()
        val factory = mock<MessageLoaderHelperFactory>()
        val accounts: LegacyAccountManager = if (useStartupAccounts) org.koin.core.context.GlobalContext.get().get() else mock()
        val account = UiFakeLegacyAccount.create().copy(showPictures = showPictures, isFinishedSetup = isFinishedSetup)
        val readerModel = FixtureReaderViewModel()
        val reference = MessageReference(account.id, 9L, "reader-loading-fixture")
        whenever(factory.createForMessageView(any(), any(), any(), any())).thenReturn(loader)
        whenever(accounts.findById(account.id)).thenReturn(account)
        whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(account)
        loadKoinModules(module {
            single<WebViewConfigProvider> {
                mock { on { createForMessageView() }.thenReturn(app.smallthings.email.legacy.view.WebViewConfig(false, true, 100)) }
            }
            single<MessageLoaderHelperFactory> { factory }
            single<LegacyAccountManager> { accounts }
            contactRepository?.let { contacts ->
                single<ContactRepository> { contacts }
                single<ContactPermissionResolver> {
                    mock { on { hasContactPermission() }.thenReturn(true) }
                }
            }
            viewModel<MessageReaderViewContract.ViewModel<Part>> { readerModel }
            single(named("MessageView")) {
                val cssClasses = mock<CssClassNameProvider> {
                    on { rootClassName }.thenReturn("reader")
                    on { mainContentClassName }.thenReturn("body")
                }
                DisplayHtml(HtmlSettings(useDarkMode = false, useFixedWidthFont = false), cssClasses, emptyList())
            }
        })
        val oldPaused = ShadowChoreographer.isPaused()
        val oldDelay = ShadowChoreographer.getFrameDelay()
        try {
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            Robolectric.buildActivity(activityClass).setup().visible().use { controller ->
                val host = controller.get()
                val reader = MessageViewFragment.newInstance(reference, false)
                if (withRetainedPages) {
                    val parent = MessageViewContainerFragment.newInstance(reference, false)
                    host.supportFragmentManager.beginTransaction().add(parent, "retained-pager").commitNow()
                    val neighbor = MessageViewFragment.newInstance(MessageReference(reference.accountId, reference.folderId, "neighbor"), false)
                    parent.childFragmentManager.beginTransaction()
                        .add(reader, "f71001").setMaxLifecycle(reader, Lifecycle.State.CREATED)
                        .add(neighbor, "f71002").setMaxLifecycle(neighbor, Lifecycle.State.CREATED)
                        .commitNow()
                } else {
                    host.supportFragmentManager.beginTransaction()
                        .add(reader, "reader")
                        .setMaxLifecycle(reader, Lifecycle.State.CREATED)
                        .commitNow()
                }
                val session = Session(controller, reader, loader, factory, reference, account, accounts, readerModel)
                try {
                    if (focusWindow) {
                        // Session has attached the real reader and advanced the first window traversal.
                        assertTrue(host.window.decorView.isAttachedToWindow)
                        controller.windowFocusChanged(true)
                        assertTrue(session.top.hasWindowFocus())
                    }
                    session.testBody()
                } finally {
                    session.close()
                }
            }
        } finally {
            ShadowChoreographer.setFrameDelay(oldDelay)
            ShadowChoreographer.setPaused(oldPaused)
        }
    }

    private class FixtureReaderViewModel :
        MessageReaderViewContract.ViewModel<Part>(MessageReaderViewContract.State()) {
        override fun event(event: MessageReaderViewContract.Event<Part>) = Unit
    }

    private class Session(
        val activityController: org.robolectric.android.controller.ActivityController<out Host>,
        val reader: MessageViewFragment,
        private val loader: MessageLoaderHelper,
        val loaderFactory: MessageLoaderHelperFactory,
        val reference: MessageReference,
        val account: LegacyAccount,
        private val accounts: LegacyAccountManager,
        readerModel: MessageReaderViewContract.ViewModel<Part>,
    ) {
        val host: Host = activityController.get()
        val top = LayoutInflater.from(host).inflate(R.layout.message, null) as MessageTopView
        val animator = top.findViewById<ToolableViewAnimator>(R.id.message_layout_animator)
        val localMessage = mock<LocalMessage> {
            on { subject }.thenReturn("Synthetic reader subject")
        }
        val webView = mock<NativeMessageBodyView>()
        val content = contentWithRenderer(webView)
        private var boundRenderer = webView
        val callbacks = ReflectionHelpers.getField<MessageLoaderHelper.MessageLoaderCallbacks>(reader, "messageLoaderCallbacks")
        private var selected = true
        private val failureTestAccount = MutableStateFlow<LegacyAccount?>(account)

        init {
            top.messageHeaderView = mock()
            top.setAttachmentCallback(mock())
            top.setMessageReaderViewModel(readerModel)
            top.isSelectedReader = { selected }
            val bodyFrame = top.findViewById<FrameLayout>(R.id.message_container)
            val bodyInflater = mock<LayoutInflater>()
            whenever(bodyInflater.inflate(eq(R.layout.message_container), same(bodyFrame), eq(false)))
                .thenReturn(content)
                .thenAnswer {
                    boundRenderer = mock()
                    contentWithRenderer(boundRenderer)
                }
            ReflectionHelpers.setField(top, "layoutInflater", bodyInflater)
            host.setContentView(top)
            advance(16)
            assertTrue(top.isAttachedToWindow)
            ReflectionHelpers.setField(reader, "messageTopView", top)
            ReflectionHelpers.setField(reader, "mView", top)
        }

        fun bindActualReaderViewEvents() {
            // This manually hosted view bypasses the normal onCreateView initializer.
            val selectedReader = top.isSelectedReader
            ReflectionHelpers.callInstanceMethod<Unit>(reader, "initializeMessageTopView",
                ReflectionHelpers.ClassParameter.from(MessageTopView::class.java, top))
            top.isSelectedReader = selectedReader
        }

        fun startReader() {
            ReflectionHelpers.callInstanceMethod<Unit>(reader, "startReaderLoad")
            verifySingleReaderStart()
        }

        fun verifyReaderNeverStarted() {
            verify(loader, never()).startSelectedReader(any(), any(), anyOrNull(), anyOrNull())
        }

        fun verifyNoAttachedReaderRetry() {
            verify(loader, never()).retryReaderLoad(anyOrNull())
        }

        fun verifyUnavailableAccountRetry() {
            verify(loader).retryReaderLoad(isNull())
            verify(loader, never()).retryReaderLoad(any())
        }

        fun verifySingleReaderStart() {
            verify(loader).startSelectedReader(eq(reference), same(account), isNull(), isNull())
        }

        fun verifyPlainTextRequested() {
            verify(loader).setIncludePlainText(true)
        }

        fun disallowPlainTextForReplacedSource() {
            whenever(loader.isReaderSourceUnavailableFor(same(localMessage))).thenReturn(true)
        }

        fun admitPlainTextRetry() {
            whenever(loader.retryFailedPlainTextExtraction(same(localMessage))).thenReturn(true)
        }

        fun verifyPlainTextRetryRequested() {
            verifyPlainTextRequested()
            verify(loader, times(2)).retryFailedPlainTextExtraction(same(localMessage))
            verify(loader, never()).retryReaderLoad(any())
        }

        fun bindOwnedFailureTestHeader(): MessageHeader {
            whenever(accounts.observeById(account.id)).thenReturn(failureTestAccount)
            whenever(localMessage.makeMessageReference()).thenReturn(reference)
            whenever(localMessage.databaseId).thenReturn(42L)
            whenever(localMessage.from).thenReturn(arrayOf(Address("sender@example.invalid", "Alex Rivera")))
            whenever(localMessage.getRecipients(Message.RecipientType.TO))
                .thenReturn(arrayOf(Address("team@example.invalid", "Support Team")))
            whenever(localMessage.getRecipients(Message.RecipientType.CC)).thenReturn(emptyArray())
            whenever(localMessage.getRecipients(Message.RecipientType.BCC)).thenReturn(emptyArray())
            whenever(localMessage.replyTo).thenReturn(emptyArray())
            whenever(localMessage.getHeader(any())).thenReturn(emptyArray())
            whenever(localMessage.sentDate).thenReturn(Date(1_700_000_000_000L))
            whenever(localMessage.isSet(Flag.FLAGGED)).thenReturn(true)
            val header = top.findViewById<MessageHeader>(R.id.header_container).apply {
                setOnFlagListener { }
            }
            top.messageHeaderView = header
            startReader()
            callbacks.onMessageDataLoadFinished(localMessage)
            assertTrue(header.isShown)
            return header
        }

        fun publishFailureTestAccount(current: LegacyAccount?, updateLookup: Boolean = true) {
            if (updateLookup) {
                whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(current)
                whenever(accounts.findById(account.id)).thenReturn(current)
            }
            failureTestAccount.value = current
        }

        fun failedHeaderAccountSubscriberCount() = failureTestAccount.subscriptionCount.value

        fun clickRetry(button: NativeXmlButton) {
            assertTrue(button.performClick())
            verify(loader).retryReaderLoad(same(account))
        }

        fun selectReaderMenuItem(id: Int) {
            val popup = PopupMenu(host, top).apply { inflate(R.menu.message_view_option_menu) }
            val item = checkNotNull(popup.menu.findItem(id))
            assertTrue(ReflectionHelpers.callInstanceMethod<Boolean>(
                reader,
                "selectMenuItem",
                ReflectionHelpers.ClassParameter.from(MenuItem::class.java, item),
            ))
        }

        fun currentDecodedMessage(): MessageViewInfo? = ReflectionHelpers.getField(reader, "mMessageViewInfo")

        private fun contentWithRenderer(renderer: NativeMessageBodyView) = MessageContainerView(host, null).apply {
            ReflectionHelpers.setField(this, "nativeBody", renderer)
            ReflectionHelpers.setField(this, "attachmentsContainer", LinearLayout(host))
        }

        fun currentBodyRenderer() = boundRenderer

        fun decodedBody(
            incomplete: Boolean = false,
            plain: String? = null,
            html: String = "<p>Body</p>",
            attachments: List<app.smallthings.email.legacy.mailstore.AttachmentViewInfo> = emptyList(),
        ) = MessageViewInfo(
            localMessage, incomplete, null, "Synthetic reader subject", false, html, plain, attachments,
            null, null, null, emptyList(), null,
        )

        fun downloadRemainder() {
            ReflectionHelpers.callInstanceMethod<Unit>(reader, "onDownloadButtonClicked")
            verifySingleRemainderDownload()
        }

        fun verifyRetriedRemainderDownload() {
            verify(loader, times(2)).downloadCompleteMessage()
        }

        fun verifySingleRemainderDownload() {
            verify(loader).downloadCompleteMessage()
        }

        fun deselect() {
            selected = false
            reader.setMenuVisibility(false)
        }

        fun pauseReader() {
            selected = false
            reader.onPause()
        }

        fun resumeReader() = withSelectedParent { reader.onResume() }

        fun reselectReader() = withSelectedParent { reader.setMenuVisibility(true) }

        private fun withSelectedParent(callback: () -> Unit) {
            // Supply the real pager's selected reference without mounting a second view in the fake host.
            val parent = MessageViewContainerFragment.newInstance(reference, isShowAccountIndicator = false)
            ReflectionHelpers.setField(parent, "messageReference", reference)
            val previousParent = reader.parentFragment
            selected = true
            ReflectionHelpers.setField(reader, "mParentFragment", parent)
            try {
                callback()
            } finally {
                ReflectionHelpers.setField(reader, "mParentFragment", previousParent)
            }
        }

        fun loadingIndicator(): NativeIndeterminateProgressView? =
            top.descendants.filterIsInstance<NativeIndeterminateProgressView>().singleOrNull()

        fun animatorBounds(): Rect {
            val width = View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY)
            val height = View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY)
            top.measure(width, height)
            top.layout(0, 0, 320, 480)
            return Rect(animator.left, animator.top, animator.right, animator.bottom)
        }

        fun advance(millis: Long) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        }

        fun close() {
            top.releaseMessageContent()
            ReflectionHelpers.setField(reader, "mView", null)
        }
    }
}
