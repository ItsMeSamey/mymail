package app.smallthings.email.legacy.activity

import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import android.graphics.Rect
import android.net.Uri
import android.webkit.WebResourceRequest
import android.os.Looper
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.webkit.WebViewFeature
import app.smallthings.email.feature.mail.message.list.ui.component.organism.NativeMessageItemView
import app.smallthings.email.compat.html.cleaner.HtmlHeadPrefixProvider
import app.smallthings.email.compat.html.cleaner.HtmlProcessor
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.preference.display.visualSettings.message.list.DisplayMessageListSettings
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListDateTimeFormat
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.core.preference.display.visualSettings.message.list.UiDensity
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.message.reader.api.css.CssVariableNameProvider
import app.smallthings.email.feature.mail.message.reader.api.html.MessageReaderHtmlSettingsProvider
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.ReaderTestApp
import app.smallthings.email.legacy.UiTestCoreResourceProvider
import app.smallthings.email.legacy.helper.MessageHelper
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractorFactory
import app.smallthings.email.legacy.mailstore.SaveMessageDataCreator
import app.smallthings.email.legacy.message.extractors.AttachmentInfoExtractor
import app.smallthings.email.legacy.message.html.HtmlProcessorFactory
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.AppLanguageManager
import app.smallthings.email.legacy.ui.messagelist.MessageListAdapter
import app.smallthings.email.legacy.ui.messagelist.MessageListAppearance
import app.smallthings.email.legacy.ui.messagelist.MessageListFragment
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.legacy.ui.messagelist.MessageListItemMapper
import app.smallthings.email.legacy.ui.messagelist.MessageListViewItem
import app.smallthings.email.legacy.ui.messageview.MessageViewContainerFragment
import app.smallthings.email.legacy.ui.messageview.ReaderBodyPool
import app.smallthings.email.legacy.view.allowsPictures
import app.smallthings.email.legacy.view.submission
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.WebViewConfig
import app.smallthings.email.legacy.view.WebViewConfigProvider
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.koin.core.component.inject
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

@Config(application = ReaderTestApp::class, sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class RowDownListIntegrationTest : LegacyUiRobolectricTest() {
    class Window : FragmentActivity(), ReaderBodyPool.Owner {
        override val readerBodyPool by lazy { ReaderBodyPool(this) }
    }

    class FeedFixture : androidx.fragment.app.Fragment() {
        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: android.os.Bundle?) =
            FrameLayout(requireContext())
    }

    // The real full-list admission checks run on this activity. Navigation ends at its callback.
    class Route : MessageHomeActivity() {
        override val isDrawerEnabled = false
        lateinit var opened: (MessageReference) -> Unit
        override fun openMessage(messageReference: MessageReference) = opened(messageReference)
    }

    private enum class AuthoredInput { IDLE, SELECT, DRAG, REMOTE, CID, STALE, POLICY, EARLY, NO_SPARE }
    private enum class Gesture {
        UNAVAILABLE_ACCOUNT, COMPLETE_THEN_CANCEL, CANCEL_BEFORE_SOURCE, CLICK_BEFORE_SOURCE, NO_SPARE, CANCEL_THEN_DIFFERENT_ROW,
        SECOND_ROW_HELD_THROUGH_RESET, SECOND_ROW_CANCEL_BEFORE_RESET, SECOND_ROW_UP_BEFORE_RESET, RETIRE_IN_LAYOUT,
    }

    @Test fun idleInboxWarmsOnlyExistingLocalBytesAndMatchesTheSelectedRealRowAfterDown() =
        exercise(Gesture.CLICK_BEFORE_SOURCE, AuthoredInput.IDLE)

    @Test fun earlyAuthoredClickDoesNotWaitForPreparationOrPublishItAfterSelection() =
        exercise(Gesture.CLICK_BEFORE_SOURCE, AuthoredInput.EARLY)
    @Test fun coldListAuthoredPressNeverConstructsARendererForPreparation() =
        exercise(Gesture.NO_SPARE, AuthoredInput.NO_SPARE)
    @Test fun smallLocalHtmlPrecomputesTheSelectedSourceWithoutMountingOrGrantingImages() =
        exercise(Gesture.COMPLETE_THEN_CANCEL, AuthoredInput.SELECT)
    @Test fun draggingAnAuthoredRowRetiresItsCompletedRecipeAndRetainsTheSpare() =
        exercise(Gesture.COMPLETE_THEN_CANCEL, AuthoredInput.DRAG)
    @Test fun remoteLogoPreparesOnlyTheSelectedAppearanceWhilePicturesStayBlocked() =
        exercise(Gesture.COMPLETE_THEN_CANCEL, AuthoredInput.REMOTE)
    @Test fun cidImageHtmlSkipsPressedAppearancePreparation() =
        exercise(Gesture.COMPLETE_THEN_CANCEL, AuthoredInput.CID)
    @Test fun changingTheSourceEpochAfterDownPreventsAuthoredAdoption() =
        exercise(Gesture.COMPLETE_THEN_CANCEL, AuthoredInput.STALE)
    @Test fun changingTheAccountPolicyAfterDownRejectsTheCompletedAppearance() =
        exercise(Gesture.COMPLETE_THEN_CANCEL, AuthoredInput.POLICY)

    @Test fun unavailableAccountLeavesReadySparePristineAfterLocalPreparation() = exercise(Gesture.UNAVAILABLE_ACCOUNT)
    @Test fun retiringPressedHolderDuringContentLayoutPreservesAncestorChildren() = exercise(Gesture.RETIRE_IN_LAYOUT)
    @Test fun completedRowDownNavigatesTheReadySpareBeforeAnyClick() = exercise(Gesture.COMPLETE_THEN_CANCEL)
    @Test fun cancelBeforeLocalSourceLeavesTheOriginalSparePristine() = exercise(Gesture.CANCEL_BEFORE_SOURCE)
    @Test fun quickClickRoutesWhileTheOriginalSpareIsStillReady() = exercise(Gesture.CLICK_BEFORE_SOURCE)
    @Test fun noSpareStillPreparesWithoutConstructingAWebViewOnDown() = exercise(Gesture.NO_SPARE)
    @Test fun cancelledDocumentCannotReachADifferentRowDuringImmediateReuse() = exercise(Gesture.CANCEL_THEN_DIFFERENT_ROW)
    @Test fun nextHeldRowUsesOnlyItsOwnBody() = exercise(Gesture.SECOND_ROW_HELD_THROUGH_RESET)
    @Test fun cancelledSecondRowReleasesItsBody() = exercise(Gesture.SECOND_ROW_CANCEL_BEFORE_RESET)
    @Test fun releasedSecondRowStillOpensItsOwnMessage() = exercise(Gesture.SECOND_ROW_UP_BEFORE_RESET)

    @Test fun heldRowStagesLocalDocumentOnTheReadySpare() {
        var staged: Boolean? = null
        exercise(Gesture.COMPLETE_THEN_CANCEL) { staged = it }
        assertTrue("READY spare was not staged after the bounded row source completed", checkNotNull(staged))
    }

    private class SourceGate : CoroutineDispatcher() {
        val entered = CountDownLatch(1)
        private var released = false
        private val held = mutableListOf<Pair<CoroutineContext, Runnable>>()

        @Synchronized override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (released) {
                Dispatchers.IO.dispatch(context, block)
            } else {
                held.add(context to block)
                entered.countDown()
            }
        }

        @Synchronized fun release() {
            released = true
            for ((context, block) in held) Dispatchers.IO.dispatch(context, block)
            held.clear()
        }
    }

    private fun exercise(gesture: Gesture, authored: AuthoredInput? = null, onPreparedSpareNavigation: (Boolean) -> Unit = {}) {
        val id = AccountIdFactory.create()
        val accounts: LegacyAccountManager by inject()
        val account = UiFakeLegacyAccount.create(id).copy(isFinishedSetup = true, showPictures = ShowPictures.NEVER)
        whenever(accounts.findById(id)).thenReturn(account)
        if (gesture != Gesture.UNAVAILABLE_ACCOUNT) whenever(accounts.tryGetLoadedAccount(id)).thenReturn(account)
        val stores: LocalStoreProvider by inject()
        val messages: SaveMessageDataCreator by inject()
        val attachments: AttachmentInfoExtractor by inject()
        val storage: MessageStoreManager by inject()
        val store = stores.getInstance(id)
        val marker = "Local row body fixture 7541"
        // This fixture supplies its own HTML display policy. Speculation cannot replace another policy.
        ReaderHtmlCache.shared.clear()
        try {
            val folderId = store.createLocalFolder("Touch fixture", FolderType.REGULAR)
            val uid = "row-7541"
            val mime = "From: sender@example.invalid\r\nSubject: Fixture row\r\nMIME-Version: 1.0\r\n" +
                if (authored == null) "Content-Type: text/plain; charset=utf-8\r\n\r\n$marker and literal <b>markup</b>"
                else "Content-Type: text/html; charset=utf-8\r\n\r\n<html><body style='background:#fff'>" +
                    "<p>$marker <strong>Rich source</strong></p><a href='https://example.invalid/schedule'>Schedule</a>" +
                    when (authored) {
                        AuthoredInput.REMOTE, AuthoredInput.DRAG, AuthoredInput.STALE, AuthoredInput.POLICY -> "<img src='https://example.invalid/map.png'>"
                        AuthoredInput.CID -> "<img src='cid:unavailable-map'>"
                        else -> ""
                    } + "</body></html>"
            val message = mime.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }
            val db = storage.getMessageStore(id)
            db.saveRemoteMessage(folderId, uid, messages.createSaveMessageData(message, MessageDownloadState.FULL))
            val otherUid = "row-7542"
            if (gesture == Gesture.CANCEL_THEN_DIFFERENT_ROW ||
                gesture == Gesture.SECOND_ROW_HELD_THROUGH_RESET || gesture == Gesture.SECOND_ROW_CANCEL_BEFORE_RESET ||
                gesture == Gesture.SECOND_ROW_UP_BEFORE_RESET) {
                val otherMime = mime.replace("Fixture row", "Different fixture row")
                    .replace(marker, "Different local row body 7542")
                val other = otherMime.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }
                db.saveRemoteMessage(folderId, otherUid, messages.createSaveMessageData(other, MessageDownloadState.FULL))
            }
            if (authored == AuthoredInput.IDLE) {
                for (index in 2..3) {
                    val sibling = MimeMessage.parseMimeMessage(mime.replace(marker, "Sibling $index").byteInputStream(), false)
                    db.saveRemoteMessage(folderId, "visible-$index", messages.createSaveMessageData(sibling, MessageDownloadState.FULL))
                }
            }
            val preferences = mock<MessageListPreferencesManager> {
                on { getConfig() }.thenReturn(DisplayMessageListSettings())
            }
            val mapper = MessageListItemMapper(MessageHelper(UiTestCoreResourceProvider(), mock(), preferences),
                account, preferences, null)
            val rows = db.getMessages("folder_id = ?", arrayOf(folderId.toString()), "date DESC", mapper)
            val row = rows.single { it.messageUid == uid }
            val other = rows.singleOrNull { it.messageUid == otherUid }
            val folder = store.getFolder(folderId)
            fun unread() = rows.all { !checkNotNull(folder.getMessage(it.messageUid)).isSet(Flag.SEEN) }
            assertEquals(uid, row.messageUid)
            assertFalse(row.isMessageEncrypted || row.hasAttachments || row.isInOutbox)
            assertNotEquals(row.folderId, row.account.draftsFolderId)
            assertTrue(unread())
            val options = HtmlSettings(false, false)
            val settings = mock<MessageReaderHtmlSettingsProvider> { on { create() }.thenReturn(options) }
            val processor = HtmlProcessor(setOf("reader"), object : HtmlHeadPrefixProvider {
                override val headHtml = "<meta name='viewport' content='width=device-width'>"
                override val headPrefixHtml = MessageHtmlThemeSlot.HEAD_PREFIX_HTML
            })
            val processors = mock<HtmlProcessorFactory> { on { create(options) }.thenReturn(processor) }
            val extractors = MessageViewInfoExtractorFactory(attachments, processors, UiTestCoreResourceProvider())
            fun authoritative(): app.smallthings.email.legacy.mailstore.MessageViewInfo {
                val selected = if (authored == AuthoredInput.IDLE) checkNotNull(folder.getReaderMessage(uid))
                    else checkNotNull(folder.getMessage(uid))
                val profile = app.smallthings.email.legacy.mail.FetchProfile().apply { add(app.smallthings.email.legacy.mail.FetchProfile.Item.BODY) }
                if (authored == AuthoredInput.IDLE) check(folder.fetchReaderBody(selected))
                else folder.fetch(listOf(selected), profile, null)
                val generation = ReaderHtmlCache.shared.currentGeneration()
                val owner = checkNotNull(ReaderHtmlCache.shared.messageAtGeneration(generation, id.toString(), folderId, row.databaseId, uid))
                return extractors.create(options).forHtmlDisplayOnly().extractMessageForView(selected, null, false, owner)
            }
            val sourceFactory = MessageLoaderHelperFactory(
                extractors,
                settings, mock(), accounts, stores,
            )
            val gate = SourceGate()
            ReflectionHelpers.setField(sourceFactory, "readerPreparation", gate)
            val webConfig = mock<WebViewConfigProvider> { on { createForMessageView() }.thenReturn(WebViewConfig(false, false, 100)) }
            loadKoinModules(module {
                single { sourceFactory }
                single { webConfig }
                single<AppLanguageManager> { mock() }
                single<CssVariableNameProvider> { object : CssVariableNameProvider {
                    override val blockquoteDefaultBorderLeftColor = "--quote-border"
                } }
            })
            try {
                val paused = ShadowChoreographer.isPaused()
                val delay = ShadowChoreographer.getFrameDelay()
                try {
                    ShadowChoreographer.setPaused(true)
                    ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
                    mockStatic(WebViewFeature::class.java).use { exerciseWindow(gesture, row, other, gate, marker, authored, ::authoritative,
                        sourceFactory::currentPressedAccount, { whenever(settings.create()).thenReturn(HtmlSettings(true, false)) },
                        onPreparedSpareNavigation, sourceFactory, rows.filter { it.messageUid.startsWith("visible-") }.sortedBy { it.messageUid }) {
                        val partId = checkNotNull(folder.getReaderMessage(uid)).messagePartId
                        store.database.execute(true) { db ->
                            db.execSQL("UPDATE message_parts SET data = CAST(REPLACE(CAST(data AS TEXT), ?, ?) AS BLOB) WHERE id = ?",
                                arrayOf<Any>(marker, "Edited deployment receipt", partId))
                            null
                        }
                    } }
                } finally {
                    try { ShadowChoreographer.setFrameDelay(delay) }
                    finally { ShadowChoreographer.setPaused(paused) }
                }
                assertTrue("List input alone leaves the stored message unread", unread())
            } finally {
                gate.release()
            }
        } finally {
            ReaderHtmlCache.shared.clear()
            store.delete()
            stores.removeInstance(id)
        }
    }

    private fun exerciseWindow(
        gesture: Gesture, row: MessageListItem, other: MessageListItem?, gate: SourceGate, marker: String,
        authored: AuthoredInput?, authoritative: () -> app.smallthings.email.legacy.mailstore.MessageViewInfo,
        currentAccount: (MessageLoaderHelperFactory.PreparedReaderImagePolicy) -> app.smallthings.email.core.android.account.LegacyAccount?,
        changePolicy: () -> Unit,
        onPreparedSpareNavigation: (Boolean) -> Unit,
        factory: MessageLoaderHelperFactory,
        idleSiblings: List<MessageListItem>,
        changeStoredBody: () -> Unit,
    ) {
        Robolectric.buildActivity(Window::class.java).use { controller ->
            val window = controller.get()
            window.setTheme(R.style.Theme_Legacy_Test)
            controller.create().start().postCreate(null)
            val route = Robolectric.buildActivity(Route::class.java).get()
            ReflectionHelpers.setField(route, "warmupResumed", true)
            val fragment = spy(MessageListFragment())
            doReturn(window).whenever(fragment).activity
            doReturn(window).whenever(fragment).viewLifecycleOwner
            ReflectionHelpers.setField(fragment, "fragmentListener", route)
            ReflectionHelpers.setField(fragment, "isActive", true)
            ReflectionHelpers.setField(fragment, "lastMessageClick", -1_000L)
            val appearance = MessageListAppearance(
                previewLines = 0, stars = false, senderAboveSubject = false, showContactPicture = false,
                showingThreadedList = false, backGroundAsReadIndicator = false, showAccountIndicator = false,
                density = UiDensity.Compact, dateTimeFormat = MessageListDateTimeFormat.Contextual,
            )
            val adapter = MessageListAdapter(LayoutInflater.from(window), fragment, { appearance },
                mock(), FeatureFlagProvider { FeatureFlagResult.Disabled }, mock()) { "12:34" }
            runBlocking {
                adapter.submitMessages((listOfNotNull(row, other) + idleSiblings).map { MessageListViewItem.Message(it) }, Dispatchers.Unconfined, false)
            }
            val list = RecyclerView(window).apply {
                id = R.id.message_list
                itemAnimator = null
                layoutManager = LinearLayoutManager(window)
                this.adapter = adapter
            }
            ReflectionHelpers.setField(fragment, "adapter", adapter)
            ReflectionHelpers.setField(fragment, "recyclerView", list)
            val panes = window.mountAdaptiveMailWindow()
            val feed = FeedFixture()
            window.supportFragmentManager.beginTransaction().replace(R.id.message_list_container, feed).commitNow()
            (feed.requireView() as FrameLayout).addView(list)
            controller.resume().visible().topActivityResumed(true)
            advanceOneFrame()
            controller.windowFocusChanged(true)
            advanceOneFrame()
            val decor = window.window.decorView
            val width = View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
            val height = View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY)
            decor.measure(width, height)
            decor.layout(0, 0, 600, 800)
            assertFalse(panes.isSplit)
            assertTrue(list.isShown)
            fun touch(action: Int, position: Int, down: Long, drag: Int = 0) {
                val target = rowTouchTarget(list, decor, position)
                val visible = Rect()
                assertTrue(target.getLocalVisibleRect(visible))
                val targetPoint = IntArray(2).also(target::getLocationOnScreen)
                val decorPoint = IntArray(2).also(decor::getLocationOnScreen)
                val x = (targetPoint[0] - decorPoint[0] + visible.centerX()).toFloat()
                val y = (targetPoint[1] - decorPoint[1] + visible.centerY() + drag).toFloat()
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                try { assertTrue("Decor rejected input $action", decor.dispatchTouchEvent(event)) }
                finally { event.recycle() }
            }
            val down = SystemClock.uptimeMillis()
            fun touch(action: Int) = touch(action, 0, down)
            val pool = window.readerBodyPool
            if (authored == AuthoredInput.IDLE) {
                val idle = ReflectionHelpers.getField<app.smallthings.email.legacy.ui.messageview.InboxThemePreparation>(
                    route, "inboxThemes",
                )
                try {
                    pool.warm()
                    idle.start(window, list) { factory }
                    pumpUntil("Visible authored Inbox row was not prepared before input") {
                        val work = ReflectionHelpers.getField<kotlinx.coroutines.Job?>(idle, "job")
                        work?.isCompleted == true
                    }
                    val admitted = ReflectionHelpers.getField<Map<MessageReference, *>>(idle, "ready")
                    assertEquals(setOf(row.messageReference, idleSiblings.first().messageReference), admitted.keys)
                    assertFalse(admitted.containsKey(idleSiblings.last().messageReference))
                    assertFalse(contentViews(window).any { it is NativeMessageBodyView })
                    // Other rows, including a replacement with the same folder and UID, still start normal press work.
                    for (changed in listOf(row.copy(databaseId = row.databaseId + 9999), row.copy(account = row.account.copy()),
                        idleSiblings.last())) {
                        val cancel = checkNotNull(fragment.onMessageRowDown(changed))
                        assertThat(fragment.ownsPressedDocument(changed.messageReference)).isTrue()
                        cancel()
                    }
                    touch(MotionEvent.ACTION_DOWN)
                    assertThat(fragment.ownsPressedDocument(row.messageReference)).isFalse()
                    assertThat(pool.hasReady).isTrue()
                    assertEquals(setOf(row.messageReference), admitted.keys)
                    val direct = checkNotNull(idle.take(row.messageReference))
                    assertNull(idle.take(row.messageReference.copy(uid = "absent")))
                    val info = authoritative()
                    val token = checkNotNull(window.window.decorView.windowToken)
                    val projected = checkNotNull(direct.take(info, row.account, token))
                    assertSame(info.text, projected.source)
                    assertTrue(projected.compactSource().contains(marker))
                    assertNull(direct.take(info, row.account.copy(showPictures = ShowPictures.ALWAYS), token))
                    assertNull(direct.take(info, row.account, android.os.Binder()))
                    changeStoredBody()
                    val updated = authoritative()
                    assertTrue(updated.text.contains("Edited deployment receipt"))
                    assertNull(direct.take(updated, row.account, token))
                    touch(MotionEvent.ACTION_CANCEL)
                    // A held ticket never authorizes stale content. A fresh generation also permits normal press work.
                    idle.start(window, list) { factory }
                    pumpUntil("Changed row was not prepared") {
                        ReflectionHelpers.getField<kotlinx.coroutines.Job?>(idle, "job")?.isCompleted == true
                    }
                    assertThat(admitted.containsKey(row.messageReference)).isTrue()
                    ReaderHtmlCache.shared.clear()
                    val retry = checkNotNull(fragment.onMessageRowDown(row))
                    assertThat(fragment.ownsPressedDocument(row.messageReference)).isTrue()
                    retry()
                    gate.release()
                } finally {
                    idle.clear()
                }
                return
            }
            var pending: Deferred<Long?>? = null
            var otherWork: Deferred<Long?>? = null
            var selectedLease: NativeMessageBodyView? = null
            var held = false
            try {
                val expectsSpare = gesture != Gesture.NO_SPARE
                if (expectsSpare) pool.warm()
                assertEquals(expectsSpare, pool.hasReady)
                val original = ReflectionHelpers.getField<NativeMessageBodyView?>(pool, "spare")
                if (original != null) assertNull(original.submission())
                val issuedGeneration = ReaderHtmlCache.shared.currentGeneration()
                var selections = 0
                route.opened = { reference ->
                    selections++
                    assertEquals(Gesture.CLICK_BEFORE_SOURCE, gesture)
                    assertEquals(row.messageReference, reference)
                    val expected = requireNotNull(pending)
                    assertFalse(expected.isCompleted)
                    assertTrue(fragment.ownsPressedDocument(reference))
                    assertSame("The selected host claims the running source", expected, fragment.takePressedDocument(reference))
                    assertFalse(fragment.ownsPressedDocument(reference))
                    assertTrue("Selection can obtain the original spare without waiting", pool.hasReady)
                    selectedLease = pool.acquire(window)
                    assertSame(original, selectedLease)
                }
                held = true
                touch(MotionEvent.ACTION_DOWN)
                val work = requireNotNull(ReflectionHelpers.getField<Pair<MessageReference, Deferred<Long?>>?>(
                    fragment, "pressedDocument",
                )).also { assertEquals(row.messageReference, it.first) }.second
                pending = work
                pumpUntil("DOWN did not reach the bounded local worker") { gate.entered.count == 0L }
                assertEquals("The pending read has not reserved or created a spare", expectsSpare, pool.hasReady)
                assertEquals(0, selections)
                if (authored != null && authored != AuthoredInput.EARLY && authored != AuthoredInput.NO_SPARE) {
                    val press = checkNotNull(ReflectionHelpers.getField<app.smallthings.email.legacy.ui.messageview.PressedReaderDocument?>(
                        fragment, "pressedRenderer"))
                    fun prepared(): app.smallthings.email.legacy.view.NativeReaderProjection? {
                        val field = press.javaClass.declaredFields.singleOrNull { it.name == "authoredProjection" } ?: return null
                        field.isAccessible = true
                        return field.get(press) as? app.smallthings.email.legacy.view.NativeReaderProjection
                    }
                    gate.release()
                    pumpUntil("Held real row preparation did not finish") { work.isCompleted }
                    assertEquals(issuedGeneration, runBlocking { work.await() })
                    assertTrue(pool.hasReady)
                    assertSame(original, ReflectionHelpers.getField<NativeMessageBodyView?>(pool, "spare"))
                    assertFalse(contentViews(window).any { it is NativeMessageBodyView })
                    assertNull(checkNotNull(original).submission())
                    assertFalse(original.allowsPictures)
                    assertEquals(0, selections)
                    if (authored == AuthoredInput.CID) {
                        assertNull(prepared())
                        assertFalse(press.hasLease)
                        touch(MotionEvent.ACTION_CANCEL)
                    } else {
                        val projected = checkNotNull(prepared()) { "A small fully cached HTML row had no prepared appearance on DOWN" }
                        val paintedSource = ReflectionHelpers.getField<String?>(projected, "resolved")
                        assertTrue("The worker finished resolving real selected source", paintedSource?.contains(marker) == true)
                        assertTrue(projected.source.contains("Rich source"))
                        assertTrue(projected.source.length <= 16 * 1024 && checkNotNull(paintedSource).length <= 48 * 1024)
                        assertTrue(press.hasLease)
                        if (authored == AuthoredInput.DRAG) {
                            touch(MotionEvent.ACTION_MOVE, 0, down, 96)
                            touch(MotionEvent.ACTION_CANCEL)
                            assertNull(prepared())
                            assertFalse(press.hasLease)
                            assertEquals(0, selections)
                            assertTrue(pool.hasReady)
                        } else {
                            val info = authoritative()
                            assertSame(projected.source, info.text)
                            if (authored == AuthoredInput.REMOTE) {
                                assertTrue(info.hasExternalImages)
                                assertTrue(checkNotNull(paintedSource).contains("https://example.invalid/map.png"))
                            }
                            if (authored == AuthoredInput.STALE) ReaderHtmlCache.shared.clear()
                            if (authored == AuthoredInput.POLICY) changePolicy()
                            route.opened = { ref ->
                                selections++
                                assertEquals(row.messageReference, ref)
                                val target = MessageViewContainerFragment.newInstance(ref, false)
                                fragment.transferPressedRenderer(ref, target)
                                val offered = target.pressedRenderer?.takeSelected(pool, window, info, { true }, currentAccount = currentAccount)
                                target.releasePressedRenderer()
                                if (authored == AuthoredInput.STALE || authored == AuthoredInput.POLICY) {
                                    assertNull(offered)
                                    assertTrue(pool.hasReady)
                                } else {
                                    assertSame(original, offered)
                                    val selected = checkNotNull(offered)
                                    selectedLease = selected
                                    selected.retireForSelected()
                                    selected.configure(WebViewConfig(false, false, 100))
                                    selected.display(checkNotNull(info.text), null, { null }, false) {}
                                    assertSame(projected, ReflectionHelpers.getField<Any?>(selected, "readerProjection"))
                                    assertSame(paintedSource, projected.layoutSource())
                                    assertFalse(selected.allowsPictures)
                                }
                            }
                            touch(MotionEvent.ACTION_UP)
                            advanceOneFrame()
                            assertEquals(1, selections)
                            assertNull(prepared())
                        }
                    }
                    held = false
                } else if (gesture == Gesture.UNAVAILABLE_ACCOUNT) {
                    gate.release()
                    pumpUntil("The ordinary cache read did not finish") { work.isCompleted }
                    assertEquals(issuedGeneration, runBlocking { work.await() })
                    val spare = checkNotNull(original)
                    assertTrue(pool.hasReady)
                    assertSame(spare, ReflectionHelpers.getField<NativeMessageBodyView?>(pool, "spare"))
                    assertNull(spare.submission())
                    assertFalse(contentViews(window).any { it is NativeMessageBodyView })
                    touch(MotionEvent.ACTION_CANCEL)
                    held = false
                    assertEquals(0, selections)
                } else if (gesture == Gesture.NO_SPARE) {
                    gate.release()
                    pumpUntil("No-spare cache preparation never completed") { work.isCompleted }
                    assertEquals(issuedGeneration, runBlocking { work.await() })
                    assertFalse(pool.hasReady)
                    assertNull(ReflectionHelpers.getField<NativeMessageBodyView?>(pool, "spare"))
                    assertTrue(ReflectionHelpers.getField<Set<NativeMessageBodyView>>(pool, "checkedOut").isEmpty())
                    assertFalse("DOWN mounted a WebView without a ready spare", contentViews(window).any { it is NativeMessageBodyView })
                    touch(MotionEvent.ACTION_CANCEL)
                    held = false
                    assertEquals(0, selections)
                } else if (gesture == Gesture.COMPLETE_THEN_CANCEL || gesture == Gesture.RETIRE_IN_LAYOUT || other != null) {
                    gate.release()
                    pumpUntil("Reader preparation never completed") { work.isCompleted }
                    assertEquals(issuedGeneration, runBlocking { work.await() })
                    onPreparedSpareNavigation(checkNotNull(original).submission() != null)
                    val renderer = checkNotNull(original)
                    val load = checkNotNull(renderer.submission()) {
                        "DOWN prepared the cache but never submitted a local document to the ready spare"
                    }
                    assertTrue(load.html.contains(marker))
                    assertTrue(load.html.contains("&lt;b&gt;markup&lt;/b&gt;"))
                    assertEquals(0, selections)
                    assertFalse(pool.hasReady)
                    val content = pressedStage(window)
                    assertSame(content, renderer.parent)
                    assertEquals(View.INVISIBLE, renderer.visibility)
                    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, renderer.importantForAccessibility)
                    assertFalse(renderer.allowsPictures)
                    assertNull(load.remote)
                    load.finish()
                    assertNotNull(renderer.committedPreview)
                    if (gesture == Gesture.RETIRE_IN_LAYOUT) {
                        val ancestor = window.findViewById<FrameLayout>(android.R.id.content)
                        val holder = requireNotNull(list.findViewHolderForAdapterPosition(0))
                        var retired = false
                        list.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int,
                                oldL: Int, oldT: Int, oldR: Int, oldB: Int) {
                                list.removeOnLayoutChangeListener(this)
                                assertSame(list, holder.itemView.parent)
                                val count = ancestor.childCount
                                assertSame(content, renderer.parent)
                                list.swapAdapter(null, true)
                                assertNull(holder.itemView.parent)
                                assertNotSame(content, renderer.parent)
                                assertSame(renderer, ReflectionHelpers.getField<NativeMessageBodyView>(pool, "spare"))
                                assertTrue(pool.hasReady)
                                assertEquals("Retiring a held row must preserve the traversing ancestor's children",
                                    count, ancestor.childCount)
                                retired = true
                            }
                        })
                        held = false
                        val w = View.MeasureSpec.makeMeasureSpec(ancestor.width - 8, View.MeasureSpec.EXACTLY)
                        val h = View.MeasureSpec.makeMeasureSpec(ancestor.height, View.MeasureSpec.EXACTLY)
                        ancestor.measure(w, h)
                        ancestor.layout(ancestor.left, ancestor.top, ancestor.right - 8, ancestor.bottom)
                        assertTrue("List layout must retire the attached pressed holder", retired)
                        assertEquals(0, selections)
                        return@use
                    }
                    touch(MotionEvent.ACTION_CANCEL)
                    held = false
                    assertNotSame(content, renderer.parent)
                    load.finish()
                    assertNull(renderer.committedPreview)
                    assertEquals(0, selections)
                    if (other != null) {
                        assertTrue("Canceled message is immediately cleared", pool.hasReady)
                        assertFalse(fragment.ownsPressedDocument(row.messageReference))
                        if (gesture != Gesture.CANCEL_THEN_DIFFERENT_ROW) {
                            val otherDown = SystemClock.uptimeMillis()
                            touch(MotionEvent.ACTION_DOWN, 1, otherDown)
                            val otherPending = ReflectionHelpers.getField<Pair<MessageReference, Deferred<Long?>>?>(
                                fragment, "pressedDocument",
                            )
                            assertEquals(other.messageReference, otherPending?.first)
                            val source = requireNotNull(otherPending).second
                            otherWork = source
                            pumpUntil("Second row preparation did not finish") { source.isCompleted }
                            assertEquals(issuedGeneration, runBlocking { source.await() })
                            assertSame(content, renderer.parent)
                            val next = checkNotNull(renderer.submission())
                            assertTrue(next.html.contains("Different local row body 7542"))
                            assertFalse(next.html.contains(marker))
                            assertNull(next.remote)
                            if (gesture == Gesture.SECOND_ROW_UP_BEFORE_RESET) {
                                route.opened = { reference ->
                                    selections++
                                    assertEquals(other.messageReference, reference)
                                }
                                touch(MotionEvent.ACTION_UP, 1, otherDown)
                                advanceOneFrame()
                                assertEquals(1, selections)
                            } else {
                                touch(MotionEvent.ACTION_CANCEL, 1, otherDown)
                                assertNull(renderer.submission())
                                assertTrue(pool.hasReady)
                            }
                            return@use
                        }
                        route.opened = { reference ->
                            selections++
                            assertEquals(other.messageReference, reference)
                            otherWork = requireNotNull(fragment.takePressedDocument(reference))
                            val child = MessageViewContainerFragment.newInstance(reference, false)
                            fragment.transferPressedRenderer(reference, child)
                            child.pressedRenderer?.let { press ->
                                // The second row may finish its local read between down and click.
                                assertEquals(other.messageReference, press.reference)
                                val fresh = checkNotNull(renderer.submission())
                                assertTrue(fresh.html.contains("Different local row body 7542"))
                                assertFalse(fresh.html.contains(marker))
                                child.releasePressedRenderer(press)
                            }
                            selectedLease = pool.acquire(window)
                            assertSame("A cleared spare can serve another message", renderer, selectedLease)
                            assertNull(selectedLease?.committedPreview)
                        }
                        val otherDown = SystemClock.uptimeMillis()
                        touch(MotionEvent.ACTION_DOWN, 1, otherDown)
                        touch(MotionEvent.ACTION_UP, 1, otherDown)
                        advanceOneFrame()
                        assertEquals(1, selections)
                        val otherSource = checkNotNull(otherWork)
                        pumpUntil("The unrelated selected row's advisory cache never completed") { otherSource.isCompleted }
                        assertEquals(issuedGeneration, runBlocking { otherSource.await() })
                        assertNull(renderer.submission())
                        assertNull(renderer.committedPreview)
                        assertFalse(contentViews(window).any { it is NativeMessageBodyView })
                    }
                } else {
                    touch(if (gesture == Gesture.CANCEL_BEFORE_SOURCE) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP)
                    held = false
                    advanceOneFrame()
                    assertEquals(if (gesture == Gesture.CLICK_BEFORE_SOURCE) 1 else 0, selections)
                    assertFalse("The list no longer owns this press", fragment.ownsPressedDocument(row.messageReference))
                    if (gesture == Gesture.CANCEL_BEFORE_SOURCE) {
                        assertTrue("CANCEL must retire the blocked source before IO is released", work.isCancelled)
                    } else {
                        assertTrue("The host owns an active read after the row's click cleanup", work.isActive)
                    }
                    gate.release()
                    pumpUntil("The gesture source did not finish") { work.isCompleted }
                    if (gesture == Gesture.CLICK_BEFORE_SOURCE) {
                        assertFalse(work.isCancelled)
                        assertEquals("The claimed source really finished its bounded cache preparation",
                            issuedGeneration, runBlocking { work.await() })
                        assertSame(original, selectedLease)
                        assertFalse(pool.hasReady)
                    } else {
                        assertTrue(pool.hasReady)
                        assertSame(original, ReflectionHelpers.getField<NativeMessageBodyView>(pool, "spare"))
                    }
                    assertNull(checkNotNull(original).submission())
                    val content = pressedStage(window)
                    assertFalse("Late source publication must not stage a second renderer",
                        (0 until content.childCount).any { content.getChildAt(it) is NativeMessageBodyView })
                }
            } finally {
                if (held) touch(MotionEvent.ACTION_CANCEL)
                pending?.cancel()
                otherWork?.cancel()
                gate.release()
                pending?.let { work -> pumpUntil("Source cleanup timed out") { work.isCompleted } }
                otherWork?.let { work -> pumpUntil("Other source cleanup timed out") { work.isCompleted } }
                selectedLease?.let(pool::release)
                pool.close()
            }
        }
    }

    private fun pressedStage(window: Window): FrameLayout =
        requireNotNull(window.findViewById<FrameLayout>(R.id.reader_pressed_document_stage))

    private fun contentViews(window: Window): List<View> {
        val content = pressedStage(window)
        return (0 until content.childCount).map(content::getChildAt)
    }

    private fun rowTouchTarget(list: RecyclerView, decor: View, position: Int): NativeMessageItemView {
        val holder = requireNotNull(list.findViewHolderForAdapterPosition(position)) {
            "Row DOWN precondition: no bound holder at adapter position $position"
        }
        val item = holder.itemView as ViewGroup
        val children = (0 until item.childCount).map(item::getChildAt)
        val target = requireNotNull(children.filterIsInstance<NativeMessageItemView>().singleOrNull()) {
            "Row DOWN precondition: expected one direct NativeMessageItemView; found ${children.map { it.javaClass.simpleName }}"
        }
        val state = "listShown=${list.isShown}, listAttached=${list.isAttachedToWindow}, listFocus=${list.hasWindowFocus()}, " +
            "listSize=${list.width}x${list.height}, listVisibility=${list.visibility}, " +
            "decorShown=${decor.isShown}, decorAttached=${decor.isAttachedToWindow}, decorFocus=${decor.hasWindowFocus()}, " +
            "decorSize=${decor.width}x${decor.height}, decorVisibility=${decor.visibility}, " +
            "windowVisibility=${decor.windowVisibility}, targetShown=${target.isShown}, " +
            "targetAttached=${target.isAttachedToWindow}, targetClickable=${target.isClickable}, " +
            "targetHasClickListener=${target.hasOnClickListeners()}, targetSize=${target.width}x${target.height}"
        assertTrue("Row DOWN precondition: list is not shown ($state)", list.isShown)
        assertTrue("Row DOWN precondition: list lacks real window focus ($state)", list.hasWindowFocus())
        assertTrue("Row DOWN precondition: native row is not clickable ($state)", target.isClickable)
        return target
    }

    private fun advanceOneFrame() {
        ShadowSystemClock.advanceBy(Duration.ofMillis(16))
        val main = shadowOf(Looper.getMainLooper())
        repeat(256) {
            if (main.isIdle) return
            main.runOneTask()
        }
        check(main.isIdle) { "A single fixture frame did not settle in 256 main callbacks" }
    }

    // The gated IO uses real threads. Run only immediately due callbacks while the finger is down.
    private fun pumpUntil(message: String, done: () -> Boolean) {
        val watchdog = Executors.newSingleThreadScheduledExecutor()
        val expired = CountDownLatch(1)
        try {
            watchdog.schedule({ expired.countDown() }, 5, TimeUnit.SECONDS)
            val main = shadowOf(Looper.getMainLooper())
            repeat(5_000) {
                if (done()) return
                for (task in 0 until 32) {
                    if (done() || main.isIdle) break
                    main.runOneTask()
                }
                if (done()) return
                check(!expired.await(1, TimeUnit.MILLISECONDS)) { message }
            }
            error(message)
        } finally {
            watchdog.shutdownNow()
        }
    }
}
