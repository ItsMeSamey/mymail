package app.smallthings.email.legacy.activity

import app.smallthings.email.core.ui.nativeui.NativeNoticeHost
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import org.smallthingz.ui.MaterialActionButton
import app.smallthings.email.readerdiagnostic.DigestCssLibrary
import app.smallthings.email.readerdiagnostic.DigestCssHost
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.legacy.mailstore.MessageListCache
import app.smallthings.email.legacy.mailstore.LocalMessage
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.fragment.ConfirmationDialogFragment
import app.smallthings.email.legacy.mailstore.OutboxDeliveryStatus
import app.smallthings.email.legacy.mailstore.OutboxDraftMoveResult
import app.smallthings.email.legacy.ui.messagelist.LegacyMessageListFragment
import app.smallthings.email.legacy.ui.messagelist.MessageListAdapter
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsDataStore
import java.util.concurrent.CompletableFuture
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl
import android.app.Dialog
import android.widget.Button
import app.smallthings.email.core.android.testing.advancePausedFrames
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.descendants
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
import app.smallthings.email.android.appModule
import app.smallthings.email.app.common.FeatureFlagApplication
import app.smallthings.email.backend.api.BackendFactory
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.compat.legacy.mailstore.CreateFolderInfo
import app.smallthings.email.compat.legacy.mailstore.FolderSettings
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.FolderMode
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.ui.component.organism.NativeMessageItemView
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.ui.messagelist.item.NativeMessageViewHolder
import app.smallthings.email.legacy.ui.messageview.MessageViewContainerFragment
import app.smallthings.email.legacy.view.NativeMessageBodyView
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.koin.core.context.stopKoin
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.util.ReflectionHelpers


/** The ordinary app graph opens a private local account. The synthetic transport supplies no messages. */
class WireReopenApplication : FeatureFlagApplication() {
    override val appName = "email"
    override val appVersion = "0.1.0"
    override val buildType = "debug"
    override fun provideAppModule() = appModule

    override fun attachBaseContext(base: Context?) {
        super.attachBaseContext(base)
        val koin = GlobalContext.get()
        koin.declare<net.thunderbird.components.core.logging.Logger>(net.thunderbird.components.core.logging.testing.TestLogger(), allowOverride = true)
        val factory = object : BackendFactory { override fun createBackend(accountId: AccountId): Backend = mock() }
        koin.declare<BackendManager>(BackendManager(mapOf("imap" to factory), koin.get()), allowOverride = true)
    }

    override fun onTerminate() {
        try { super.onTerminate() } finally { stopKoin() }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = WireReopenApplication::class, sdk = [35], qualifiers = "w411dp-h820dp-mdpi",
    instrumentedPackages = ["org.smallthingz.blitz"],
    shadows = [DigestCssHost::class, DigestCssLibrary::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class SelectedWireHomeTest {
    private var ownerState = "before selection"
    private val phases = CopyOnWriteArrayList<String>()
    private val digestUid = "42"
    private val otherUid = "43"
    private val neighborMarker = "Independent neighboring receipt"

    @Test fun ordinaryHomeReopenUsesThePreviousWire() = journey(background = false)
    @Test fun ordinaryHomeStopExpiresWireBeforeTheNextOpen() = journey(background = true)

    @Test
    @Config(qualifiers = "w1000dp-h1280dp-port-mdpi")
    fun resizingTheActualHomeKeepsTheReaderUntilCompactBack() =
        journey(background = false, resize = true)

    private fun visibleRow(home: MessageHomeActivity, uid: String): NativeMessageItemView? {
        val list = home.findViewById<RecyclerView>(R.id.message_list) ?: return null
        return list.descendants.filterIsInstance<NativeMessageItemView>().singleOrNull {
            it.isShown && (list.findContainingViewHolder(it) as? NativeMessageViewHolder)?.actionableItem?.messageUid == uid
        }
    }

    private fun verifyThreadRail(home: MessageHomeActivity, accountId: AccountId, folder: Long) {
        val manager = home.supportFragmentManager
        val feed = home.findViewById<View>(R.id.message_list_container)
        val reader = home.findViewById<View>(R.id.message_view_container)
        val rail = home.findViewById<View>(R.id.adaptive_folder_rail)
        val divider = home.findViewById<View>(R.id.folder_rail_divider)
        val mailbox = manager.findFragmentById(feed.id) as LegacyMessageListFragment
        val list = home.findViewById<RecyclerView>(R.id.message_list)
        val holder = list.findContainingViewHolder(checkNotNull(visibleRow(home, otherUid))) as NativeMessageViewHolder
        val selected = checkNotNull(holder.actionableItem)
        check(selected.account.id == accountId && selected.threadRoot > 0)
        home.showThread(accountId, selected.threadRoot)
        await("nested wide thread with no navigable folder rail") {
            manager.backStackEntryCount == 1 && !rail.isShown && !divider.isShown && feed.isShown && reader.isShown &&
                visibleRow(home, otherUid) != null && visibleRow(home, digestUid) == null
        }
        home.onBackPressedDispatcher.onBackPressed()
        await("wide thread Back restores the original account, folder, and rail") {
            manager.backStackEntryCount == 0 && manager.findFragmentById(feed.id) === mailbox &&
                rail.isShown && divider.isShown && visibleRow(home, digestUid) != null &&
                visibleRow(home, otherUid) != null
        }
        check(mailbox.localSearch.accountIds.single() == accountId && mailbox.localSearch.folderIds.single() == folder)
    }

    private fun verifyWideSearch(intent: android.content.Intent) {
        Robolectric.buildActivity(MessageSearchActivity::class.java, intent).setup().visible().use { controller ->
            controller.windowFocusChanged(true)
            val results = controller.get()
            val feed = results.findViewById<View>(R.id.message_list_container)
            val reader = results.findViewById<View>(R.id.message_view_container)
            val rail = results.findViewById<View>(R.id.adaptive_folder_rail)
            val divider = results.findViewById<View>(R.id.folder_rail_divider)
            await("wide search results without unavailable folder navigation") {
                visibleRow(results, otherUid) != null && feed.isShown && reader.isShown &&
                    !rail.isShown && !divider.isShown
            }
        }
    }

    // A paused SDK must dispatch distinct vsync times for the real Inbox row color transition after Back.
    private fun withNormalBackFrames(action: () -> Unit) {
        val paused = org.robolectric.shadows.ShadowChoreographer.isPaused()
        val delay = org.robolectric.shadows.ShadowChoreographer.getFrameDelay()
        try {
            org.robolectric.shadows.ShadowChoreographer.setPaused(true)
            org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
            val clock = android.view.Choreographer.getInstance()
            val frames = mutableListOf<Long>()
            val tick = object : android.view.Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    frames += frameTimeNanos
                    if (frames.size < 2) clock.postFrameCallback(this)
                }
            }
            clock.postFrameCallback(tick)
            try {
                action()
                check(frames.size == 2 && frames[1] > frames[0]) { "SDK vsync did not advance across normal Back: $frames" }
                println("Natural Back SDK vsync delta ns=" + (frames[1] - frames[0]))
            } finally {
                clock.removeFrameCallback(tick)
            }
        } finally {
            try { org.robolectric.shadows.ShadowChoreographer.setFrameDelay(delay) }
            finally { org.robolectric.shadows.ShadowChoreographer.setPaused(paused) }
        }
    }

    private fun await(stage: String, test: () -> Boolean) {
        val stop = System.nanoTime() + TimeUnit.SECONDS.toNanos(24)
        while (System.nanoTime() < stop) {
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            if (test()) return
            Thread.sleep(4)
        }
        error("Missing $stage. Owner=$ownerState. Phases=$phases. Native events=" + DigestCssHost.parts.toList())
    }

    private fun tap(root: View, target: View, visible: android.graphics.Rect? = null) {
        val xy = IntArray(2).also(target::getLocationInWindow)
        val x = xy[0] + (visible?.exactCenterX() ?: (target.width * .55f))
        val y = xy[1] + (visible?.exactCenterY() ?: (target.height * .5f))
        val viewRoot = View::class.java.getDeclaredMethod("getViewRootImpl").invoke(root)
        val dispatch = viewRoot.javaClass.getMethod("dispatchInputEvent", InputEvent::class.java,
            Class.forName("android.view.InputEventReceiver"))
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            dispatch.invoke(viewRoot, e, null)
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
        }
    }

    @Test fun confirmedReaderDeleteCanUndoBeforeTheOriginalRowChanges() =
        journey(background = false, deleteUndo = true)

    @Test fun displayPreferenceChangePreservesTheMailboxAndItsPendingUndo() =
        journey(background = false, deleteUndo = true, changeDisplay = true)

    @Test fun accountChooserPreservesAnActionableUndoWindowAfterLongBrowsing() =
        journey(background = false, deleteUndo = true, holdChooser = true)

    @Test fun secondMessagesDeleteConfirmationReleasesTheOutboxOwnerWithoutSending() {
        val app = ApplicationProvider.getApplicationContext<WireReopenApplication>()
        val graph = GlobalContext.get()
        val manager = graph.get<LegacyAccountManager>()
        val account = graph.get<AccountDefaultsProvider>().applyDefaults(UiFakeLegacyAccount.create(
            email = "fixture@example.invalid", identities = listOf(Identity(email = "fixture@example.invalid")),
        )).copy(automaticCheckIntervalMinutes = -1, folderSyncMode = FolderMode.NONE, folderPushMode = FolderMode.NONE,
            isNotifyNewMail = false, isNotifySync = false, isFinishedSetup = false)
        runBlocking { manager.create(account) }
        val store = graph.get<LocalStoreProvider>().getInstance(account.id)
        val drafts = store.createLocalFolder("Drafts", FolderType.DRAFTS)
        val folder = graph.get<OutboxFolderManager>().getOutboxFolderIdSync(account.id)
        runBlocking { checkNotNull(manager.update(account.id) { it.copy(isFinishedSetup = true, draftsFolderId = drafts) }) }
        val controller = graph.get<MessagingController>()
        val backend = graph.get<BackendManager>().getBackend(account.id)
        fun queue(subject: String): LocalMessage {
            val wire = "From: fixture@example.invalid\r\nTo: target@example.invalid\r\nSubject: $subject\r\n" +
                "Message-ID: <$subject@example.invalid>\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n$subject"
            val id = controller.queueMessageForSending(account.id, MimeMessage.parseMimeMessage(wire.byteInputStream(), false), null)
            return checkNotNull(store.getFolder(folder).getMessage(id))
        }
        val first = queue("first")
        val second = queue("second")
        // B represents an earlier abandoned Delete. A is ready to send when the user selects it.
        check(store.outboxStateRepository.pauseForDelete(second.databaseId, folder, second.uid))
        val settings = graph.get<GeneralSettingsDataStore>()
        val confirmations = checkNotNull(settings.getStringSet("confirm_actions", null))
        try {
            settings.putStringSet("confirm_actions", (confirmations + "delete").toMutableSet())
            check("delete" in settings.getStringSet("confirm_actions", null).orEmpty())
            val search = LocalMessageSearch().apply { addAccountId(account.id); addAllowedFolder(folder) }
            val intent = MessageHomeActivity.intentDisplaySearch(app, search, true, false, false)
            Robolectric.buildActivity(MessageHomeActivity::class.java, intent).setup().visible().use { owner ->
                owner.windowFocusChanged(true)
                val home = owner.get()
                val root = home.window.decorView as ViewGroup
                val model = ViewModelProvider(home)[DeleteUndoViewModel::class.java]
                fun row(id: Long): NativeMessageItemView? {
                    val list = home.findViewById<RecyclerView>(R.id.message_list) ?: return null
                    return root.descendants.filterIsInstance<NativeMessageItemView>().singleOrNull {
                        it.isShown && (list.findContainingViewHolder(it) as? NativeMessageViewHolder)?.actionableItem?.databaseId == id
                    }
                }
                fun confirmation(message: LocalMessage): Dialog {
                    await("original Outbox row ${message.databaseId}") { row(message.databaseId) != null }
                    check(checkNotNull(row(message.databaseId)).performLongClick())
                    val list = checkNotNull(home.findViewById<RecyclerView>(R.id.message_list))
                    check((list.adapter as MessageListAdapter).selectedMessages.single().databaseId == message.databaseId)
                    var delete: View? = null
                    await("selected Outbox row's contextual Delete") {
                        delete = root.descendants.singleOrNull {
                            it.id == R.id.delete && it.isEnabled && it.isShown && it.width > 0 && it.height > 0
                        }
                        delete != null
                    }
                    tap(root, checkNotNull(delete))
                    val tag = "dialog-${R.id.dialog_confirm_delete}"
                    var dialog: Dialog? = null
                    await("registered Delete confirmation for ${message.databaseId}") {
                        val fragment = home.supportFragmentManager.findFragmentByTag(tag) as? ConfirmationDialogFragment
                        dialog = fragment?.dialog
                        fragment?.isResumed == true && dialog?.isShowing == true && dialog?.window?.decorView?.isAttachedToWindow == true
                    }
                    val active = checkNotNull(dialog)
                    val decor = checkNotNull(active.window).decorView as ViewGroup
                    val viewRoot = ReflectionHelpers.callInstanceMethod<Any>(decor, "getViewRootImpl")
                    val registered: ShadowViewRootImpl = Shadow.extract(viewRoot)
                    registered.callDispatchResized()
                    owner.windowFocusChanged(false)
                    registered.callWindowFocusChanged(true)
                    advancePausedFrames(1000)
                    await("registered foreground Delete sheet") { decor.hasWindowFocus() && decor.isShown }
                    return active
                }
                withNormalBackFrames {
                    await("both messages in the real Outbox") {
                        val list = home.supportFragmentManager.findFragmentById(R.id.message_list_container) as? LegacyMessageListFragment
                        list?.isOutbox == true && row(first.databaseId) != null && row(second.databaseId) != null
                    }
                    val a = confirmation(first)
                    val decor = checkNotNull(a.window).decorView as ViewGroup
                    val positive = decor.descendants.filterIsInstance<Button>().single {
                        it.text == home.getString(R.string.dialog_confirm_delete_confirm_button)
                    }
                    check(positive.performClick())
                    await("A confirmation finishes") { !a.isShowing }
                    owner.windowFocusChanged(true)
                    await("actionable A Undo with B still visible in the same Outbox") {
                        model.current?.holdsOutbox == true && row(first.databaseId) == null && row(second.databaseId) != null &&
                            root.descendants.filterIsInstance<NativeNoticeHost>().any { it.acceptsNativeInput && it.isShown && it.hasWindowFocus() }
                    }
                    check(controller.getOutboxDeliveryStatus(first.makeMessageReference()) == OutboxDeliveryStatus.SENDING)
                    controller.sendPendingMessagesSynchronous(account.id)
                    val b = confirmation(second)
                    shadowOf(Looper.getMainLooper()).idleFor(6, TimeUnit.SECONDS)
                    check(b.isShowing && home.lifecycle.currentState == Lifecycle.State.RESUMED)
                    check(model.current == null && controller.getOutboxDeliveryStatus(first.makeMessageReference()) == OutboxDeliveryStatus.PAUSED_FOR_DELETE) {
                        "B's registered Delete confirmation retained A's Outbox ownership"
                    }
                    controller.sendPendingMessagesSynchronous(account.id)
                    verify(backend, never()).sendMessage(any())
                    b.onBackPressedDispatcher.onBackPressed()
                    await("Back dismisses B's confirmation") { !b.isShowing }
                    owner.windowFocusChanged(true)
                    val intact = checkNotNull(store.getFolder(folder).getLiveMessage(second.databaseId))
                    check(intact.uid == second.uid && store.outboxStateRepository.isPausedForDelete(second.databaseId))
                    val result = CompletableFuture<OutboxDraftMoveResult>()
                    controller.moveToDraftsFolder(account.id, folder, listOf(first.makeMessageReference()), false) { result.complete(it) }
                    await("A returns to Drafts without delivery") { result.isDone }
                    check(result.get() == OutboxDraftMoveResult.MOVED)
                    verify(backend, never()).sendMessage(any())
                }
            }
        } finally {
            settings.putStringSet("confirm_actions", confirmations.toMutableSet())
        }
    }

    private fun journey(
        background: Boolean,
        deleteUndo: Boolean = false,
        changeDisplay: Boolean = false,
        holdChooser: Boolean = false,
        resize: Boolean = false,
    ) {
        val cache = ReaderHtmlCache.shared
        cache.clear()
        DigestCssHost.parts.clear()
        val app = ApplicationProvider.getApplicationContext<WireReopenApplication>()
        val koin = GlobalContext.get()
        val manager = koin.get<LegacyAccountManager>()
        val initial = koin.get<AccountDefaultsProvider>().applyDefaults(UiFakeLegacyAccount.create(
            email = "fixture@example.invalid", identities = listOf(Identity(email = "fixture@example.invalid")),
        )).copy(automaticCheckIntervalMinutes = -1, folderSyncMode = FolderMode.NONE, folderPushMode = FolderMode.NONE,
            showPictures = ShowPictures.NEVER, isNotifyNewMail = false, isNotifySync = false, isFinishedSetup = false)
        val folder = runBlocking {
            manager.create(initial)
            val store = koin.get<MessageStoreManager>().getMessageStore(initial.id)
            val id = store.createFolders(listOf(CreateFolderInfo("INBOX", "Inbox", FolderType.INBOX,
                FolderSettings(25, true, false, false, false, false)))).single()
            val local = koin.get<BackendStorageFactory>().createBackendStorage(initial.id).getFolder("INBOX")
            val digest = checkNotNull(javaClass.getResourceAsStream("/reader/wire-250.eml.gz"))
                .let { java.util.zip.GZIPInputStream(it) }.use { MimeMessage.parseMimeMessage(it, false) }.apply { uid = digestUid }
            local.saveMessage(digest, MessageDownloadState.FULL)
            val hour = 11
            val neighbor = "From: Sender <sender@example.invalid>\r\nTo: fixture@example.invalid\r\nSubject: Neighbor\r\n" +
                "Date: Tue, 1 Jan 2030 ${hour}:00:00 +0000\r\nMessage-ID: <neighbor@example.invalid>\r\n" +
                "MIME-Version: 1.0\r\nContent-Type: text/html; charset=utf-8\r\nContent-Transfer-Encoding: 8bit\r\n\r\n" +
                "<html><body><p>$neighborMarker</p></body></html>"
            local.saveMessage(MimeMessage.parseMimeMessage(neighbor.byteInputStream(), false).apply { uid = otherUid }, MessageDownloadState.FULL)
            checkNotNull(manager.update(initial.id) { it.copy(isFinishedSetup = true, inboxFolderId = id, autoExpandFolderId = id) })
            id
        }
        val search = LocalMessageSearch().apply { addAccountId(initial.id); addAllowedFolder(folder) }
        val intent = MessageHomeActivity.intentDisplaySearch(app, search, true, false, false)
        var restoreDisplay: (() -> Unit)? = null
        ReaderOpenQaTrace.observeForQa { _, stage, _, _, _ -> phases += stage }
        try {
            Robolectric.buildActivity(MessageHomeActivity::class.java, intent).setup().visible().use { owner ->
                owner.windowFocusChanged(true)
                var home = owner.get()
                var root = home.window.decorView as ViewGroup
                fun list() = home.findViewById<RecyclerView>(R.id.message_list)
                fun row(uid: String) = visibleRow(home, uid)
                fun container() = home.supportFragmentManager.findFragmentById(R.id.message_view_container) as? MessageViewContainerFragment
                fun selectedBody(uid: String): NativeMessageBodyView? {
                    val pane = container()
                    val page = pane?.readerForMcpFormat()
                    val ownsPane = pane != null && home.ownsReaderPane(pane)
                    val ownsPage = page != null && pane?.ownsReaderAction(page) == true
                    val body = page?.view?.findViewById<NativeMessageBodyView>(R.id.message_content)
                    val parent = body?.parent as? app.smallthings.email.legacy.ui.messageview.MessageContainerView
                    val generation = parent?.let { ReflectionHelpers.getField<Long?>(it, "nativeDocumentGeneration") }
                    val expected = parent?.let { ReflectionHelpers.getField<Long>(it, "documentGeneration") }
                    val displayed = (page?.view as? ViewGroup)?.let { view ->
                        (sequenceOf(view as View) + view.descendants).filterIsInstance<app.smallthings.email.legacy.ui.messageview.MessageTopView>()
                            .firstOrNull()?.hasDisplayedMessageBody()
                    } == true
                    ownerState = "uid=${page?.messageReference?.uid} ownsPane=$ownsPane ownsPage=$ownsPage " +
                        "topDisplayed=$displayed committed=$generation current=$expected drawn=${page?.bodyPresented} " +
                        "view=${body?.width}x${body?.height} shown=${body?.isShown} attached=${body?.isAttachedToWindow} " +
                        "bodyToken=${System.identityHashCode(body?.windowToken)} rootToken=${System.identityHashCode(root.windowToken)}"
                    if (page?.messageReference?.uid != uid || !ownsPane || !ownsPage || !displayed ||
                        generation == null || generation != expected) return null
                    return body?.takeIf { it.isShown && it.isAttachedToWindow && it.windowToken === root.windowToken }
                }

                // Use the already measured, registered window; never advance the selected receiver by force-measuring it.
                fun paintedWords(body: NativeMessageBodyView, words: String): Int {
                    val label = body.descendants.filterIsInstance<TextView>().firstOrNull {
                        it.text.toString().contains(words) && it.isShown && it.alpha == 1f && it.getLocalVisibleRect(android.graphics.Rect())
                    } ?: error("No current fully attached words '$words': $ownerState")
                    val crop = android.graphics.Rect()
                    check(label.getLocalVisibleRect(crop))
                    root.offsetDescendantRectToMyCoords(label, crop)
                    check(crop.intersect(0, 0, root.width, root.height) && crop.width() > 0 && crop.height() > 0)
                    fun capture(): IntArray {
                        val bitmap = android.graphics.Bitmap.createBitmap(crop.width(), crop.height(), android.graphics.Bitmap.Config.ARGB_8888)
                        try {
                            val canvas = android.graphics.Canvas(bitmap)
                            canvas.translate(-crop.left.toFloat(), -crop.top.toFloat())
                            root.draw(canvas)
                            return IntArray(crop.width() * crop.height()).also {
                                bitmap.getPixels(it, 0, crop.width(), 0, 0, crop.width(), crop.height())
                            }
                        } finally { bitmap.recycle() }
                    }
                    val original = capture()
                    val absent = try { label.alpha = 0f; capture() } finally { label.alpha = 1f }
                    val restored = capture()
                    val changed = original.indices.count { original[it] != absent[it] && original[it] == restored[it] }
                    check(changed >= 16 && changed < original.size * 9 / 10) { "Unqualified '$words' pixels $changed/${original.size} at $crop; $ownerState" }
                    println("Selected attached-window raster '$words' pixels=$changed roi=$crop $ownerState")
                    return changed
                }
                await("visible first and second Inbox holders") { row(digestUid) != null && row(otherUid) != null }
                if (resize) {
                    val host = home.findViewById<View>(R.id.container)
                    val feed = home.findViewById<View>(R.id.message_list_container)
                    val reader = home.findViewById<View>(R.id.message_view_container)
                    val originalList = checkNotNull(home.supportFragmentManager.findFragmentById(R.id.message_list_container))
                    fun setWidth(width: Int) {
                        host.layoutParams = host.layoutParams.apply { this.width = width }
                    }
                    setWidth(411)
                    await("compact mailbox filling the constrained window") {
                        host.width == 411 && feed.width == host.width && feed.isShown && !reader.isShown &&
                            row(otherUid) != null
                    }
                    withNormalBackFrames {
                        tap(root, checkNotNull(row(otherUid)))
                        await("real selected reader after a compact tap") {
                            reader.width == host.width && !feed.isShown && selectedBody(otherUid) != null &&
                                home.usesFullscreenReaderToolbar()
                        }
                        val originalReader = checkNotNull(container())
                        val originalPage = checkNotNull(originalReader.readerForMcpFormat())
                        setWidth(ViewGroup.LayoutParams.MATCH_PARENT)
                        await("same selected reader and list side by side") {
                            host.width >= 900 && feed.width > 0 && reader.width > 0 && feed.isShown && reader.isShown &&
                                (feed.right <= reader.left || reader.right <= feed.left) &&
                                !home.usesFullscreenReaderToolbar() && selectedBody(otherUid) != null
                        }
                        check(container() === originalReader && originalReader.readerForMcpFormat() === originalPage)
                        setWidth(411)
                        await("same selected reader filling the narrowed host") {
                            host.width == 411 && reader.width == host.width && !feed.isShown &&
                                home.usesFullscreenReaderToolbar() && selectedBody(otherUid) != null
                        }
                        check(container() === originalReader && originalReader.readerForMcpFormat() === originalPage)
                        home.onBackPressedDispatcher.onBackPressed()
                        await("Back to the original compact mailbox") {
                            container() == null && !reader.isShown && feed.width == host.width && row(otherUid) != null
                        }
                        setWidth(ViewGroup.LayoutParams.MATCH_PARENT)
                        await("expanded mailbox with no reopened reader after Back") {
                            host.width >= 900 && feed.isShown && reader.isShown && container() == null && row(otherUid) != null
                        }
                        check(home.supportFragmentManager.findFragmentById(R.id.message_list_container) === originalList)
                        tap(root, checkNotNull(row(otherUid)))
                        await("message selected again in the wide window") { selectedBody(otherUid) != null }
                    }

                    // Rebuilding the window restores the mailbox and the selected message together.
                    val previous = home
                    owner.recreate()
                    home = owner.get()
                    root = home.window.decorView as ViewGroup
                    owner.windowFocusChanged(true)
                    await("selected message and mailbox in the replacement activity") {
                        home !== previous && row(otherUid) != null && !home.usesFullscreenReaderToolbar() &&
                            selectedBody(otherUid) != null
                    }
                    val restoredList = checkNotNull(home.supportFragmentManager.findFragmentById(R.id.message_list_container))
                    val list = home.findViewById<RecyclerView>(R.id.message_list)
                    val next = list.findContainingViewHolder(checkNotNull(row(digestUid))) as NativeMessageViewHolder
                    val nextReference = checkNotNull(next.actionableItem).messageReference
                    // Back and reselection are intentionally in one main-thread turn.
                    home.onBackPressedDispatcher.onBackPressed()
                    home.openMessage(nextReference)
                    home.supportFragmentManager.executePendingTransactions()
                    await("the new selection survives pending reader dismissals") { selectedBody(digestUid) != null }
                    home.onBackPressedDispatcher.onBackPressed()
                    await("wide Back dismisses only the selected message") {
                        !home.isFinishing && container() == null && row(otherUid) != null &&
                            home.supportFragmentManager.findFragmentById(R.id.message_list_container) === restoredList &&
                            home.findViewById<View>(R.id.message_view_container).isShown
                    }
                    verifyThreadRail(home, initial.id, folder)
                    check(home.startSearch("Neighbor", initial.id, folder))
                    val searchLaunch = checkNotNull(shadowOf(home).nextStartedActivity)
                    check(searchLaunch.component?.className == MessageSearchActivity::class.java.name)
                    owner.pause().stop()
                    verifyWideSearch(searchLaunch)
                    return@use
                }
                if (deleteUndo) {
                    val local = koin.get<LocalStoreProvider>().getInstance(initial.id)
                    val selected = checkNotNull(local.getFolder(folder).getMessage(otherUid))
                    val original = selected.databaseId
                    withNormalBackFrames {
                        tap(root, checkNotNull(row(otherUid)))
                        await("current actionable reader for the original neighbor row") {
                            val pane = container() ?: return@await false
                            val page = pane.readerForMcpFormat() ?: return@await false
                            val bound = ReflectionHelpers.getField<LocalMessage?>(page, "message") ?: return@await false
                            pane.stableReaderActionEpoch(page) != null && page.messageReference.uid == otherUid &&
                                bound.databaseId == original && bound.uid == otherUid && !bound.isSet(Flag.DELETED)
                        }
                        val page = checkNotNull(container()?.readerForMcpFormat())
                        page.onDelete()
                        val projection = MessageListCache.getCache(initial.id)
                        fun exactSource(): Boolean {
                            val stored = local.getFolder(folder).getMessage(original)
                            return stored?.uid == otherUid && !stored.isSet(Flag.DELETED)
                        }
                        fun activeReader() = container()?.let { pane ->
                            pane.readerForMcpFormat()?.takeIf(pane::ownsReaderAction)
                        }
                        fun hosts() = root.descendants.filterIsInstance<NativeNoticeHost>()
                        val hit = android.graphics.Rect()
                        var action: MaterialActionButton? = null
                        fun awaitUndo() = await("hittable native Undo action before the source row changes") {
                            check(exactSource()) { "Reader Delete changed the original row before presenting Undo" }
                            val host = hosts().singleOrNull {
                                it.isShown && it.hasWindowFocus() && it.acceptsNativeInput && it.width > 0 && it.height > 0 &&
                                    it.alpha >= .99f && kotlin.math.abs(it.translationY) < 1f
                            }
                            action = host?.descendants?.filterIsInstance<MaterialActionButton>()?.singleOrNull {
                                it.isEnabled && it.isShown && it.width > 0 && it.height > 0 &&
                                    it.getLocalVisibleRect(hit) && !hit.isEmpty
                            }
                            ownerState = "ready=${action != null} hidden=${projection.isHiddenInList(original, folder, otherUid, selected.uidValidity)} " +
                                "reader=${activeReader()?.messageReference?.uid} list=${list()?.isShown}"
                            action != null && projection.isHiddenInList(original, folder, otherUid, selected.uidValidity) && activeReader() == null && list()?.isShown == true
                        }
                        awaitUndo()
                        if (changeDisplay) {
                            val previous = home
                            val retained = androidx.lifecycle.ViewModelProvider(home)[DeleteUndoViewModel::class.java]
                            check(retained.current != null)
                            owner.pause().stop()
                            val settings = koin.get<app.smallthings.email.legacy.ui.settings.general.GeneralSettingsDataStore>()
                            val key = "messagelist_preview_lines"
                            val oldLines = checkNotNull(settings.getString(key, null))
                            restoreDisplay = { settings.putString(key, oldLines) }
                            settings.putString(key, if (oldLines == "1") "2" else "1")
                            // ActivityController.recreate() focuses its replacement before returning.
                            // Let its window run the initial traversal, as for a fresh registered Activity.
                            val frameClockWasPaused = org.robolectric.shadows.ShadowChoreographer.isPaused()
                            try {
                                org.robolectric.shadows.ShadowChoreographer.setPaused(false)
                                owner.restart().start().resume().postResume()
                                await("a new attached Home window in the original task") {
                                    owner.get() !== previous && owner.get().window.decorView.isAttachedToWindow
                                }
                            } finally {
                                org.robolectric.shadows.ShadowChoreographer.setPaused(frameClockWasPaused)
                            }
                            check(owner.get().window.decorView.hasWindowFocus())
                            home = owner.get()
                            root = home.window.decorView as ViewGroup
                            val restored = home.supportFragmentManager.findFragmentById(R.id.message_list_container)
                                as app.smallthings.email.legacy.ui.messagelist.LegacyMessageListFragment
                            check(restored.localSearch.accountIds.single() == initial.id)
                            check(restored.localSearch.folderIds.single() == folder)
                            check(androidx.lifecycle.ViewModelProvider(home)[DeleteUndoViewModel::class.java] === retained)
                            awaitUndo()
                        }
                        if (holdChooser) {
                            val drawer = ReflectionHelpers.getField<app.smallthings.email.feature.navigation.drawer.api.NavigationDrawer>(
                                home, "navigationDrawer",
                            )
                            val model = androidx.lifecycle.ViewModelProvider(home)[DeleteUndoViewModel::class.java]
                            val ticket = checkNotNull(model.current)
                            drawer.open()
                            await("account chooser owns the Undo window") {
                                drawer.isOpen && hosts().none { it.acceptsNativeInput }
                            }
                            shadowOf(Looper.getMainLooper()).idleFor(6, TimeUnit.SECONDS)
                            check(drawer.isOpen && model.current === ticket && exactSource())
                            home.onBackPressedDispatcher.onBackPressed()
                            awaitUndo()
                            check(!drawer.isOpen && model.current === ticket)
                            shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
                            check(exactSource() && checkNotNull(action).isShown)
                        }
                        tap(root, checkNotNull(action), hit)
                        await("Undo released its projection and left the same SQLite row intact") {
                            val hidden = projection.isHiddenInList(original, folder, otherUid, selected.uidValidity)
                            val activeNotice = hosts().any { it.isShown && it.acceptsNativeInput }
                            val intact = exactSource()
                            ownerState = "notice=$activeNotice hidden=$hidden intact=$intact " +
                                "reader=${activeReader()?.messageReference?.uid} list=${list()?.isShown}"
                            check(intact) { "Original row changed while waiting for Undo: $ownerState" }
                            !hidden && !activeNotice
                        }
                        println("Reader Delete after Undo: $ownerState")
                        await("restored ordinary Inbox row") {
                            val visible = row(otherUid) != null
                            ownerState = "row=$visible hidden=${projection.isHiddenInList(original, folder, otherUid, selected.uidValidity)} " +
                                "reader=${activeReader()?.messageReference?.uid} list=${list()?.isShown}"
                            visible
                        }
                        check(exactSource())
                    }
                    return@use
                }
                fun retainedWire(): Any? {
                    val selected = ReflectionHelpers.getField<Any?>(cache, "selectedProjection") ?: return null
                    return ReflectionHelpers.getField(selected, "wire")
                }
                fun fullNativeCalls() = DigestCssHost.parts.count { it.second > 600 }
                fun open(): Any {
                    tap(root, checkNotNull(row(digestUid)))
                    var leaf: NativeMessageBodyView? = null
                    await("current registered digest with actual visible first heading") {
                        selectedBody(digestUid)?.let { body ->
                            leaf = body.takeIf {
                                it.descendants.any { view -> view.javaClass.simpleName == "TableViewport" } &&
                                    it.descendants.filterIsInstance<TextView>().any { view ->
                                        "Preview deployment" in view.text && view.getGlobalVisibleRect(android.graphics.Rect())
                                    }
                            }
                        }
                        leaf != null
                    }
                    val body = requireNotNull(leaf)
                    check(paintedWords(body, "Preview deployment") >= 16)
                    val layout = ReflectionHelpers.getField<Any>(body, "activeLayout")
                    return ReflectionHelpers.getField(layout, "documentId")
                }
                withNormalBackFrames {
                    val first = open()
                    val cold = fullNativeCalls()
                    check(cold > 0)
                    home.onBackPressedDispatcher.onBackPressed()
                    await("Back to same authenticated row") { row(digestUid) != null && selectedBody(digestUid) == null }
                    val stored = checkNotNull(retainedWire()) { "No wire after the first actual Home commit: $ownerState" }
                    if (background) {
                        owner.pause().stop()
                        check(retainedWire() == null) { "Real Home.onStop kept the output" }
                        owner.restart().start().resume().visible().windowFocusChanged(true)
                        await("focused returned Inbox") { root.hasWindowFocus() && row(digestUid) != null }
                    } else check(retainedWire() === stored)
                    val second = open()
                    check(first !== second)
                    val total = fullNativeCalls()
                    println("REAL_HOME_WIRE background=$background calls=$cold..$total $ownerState")
                    if (background) check(total > cold) { "Real Home retained the stopped wire" }
                    else check(total == cold) { "Actual MessageTopView reopen recomputed the wire: $cold -> $total; $ownerState" }
                }
            }
        } finally {
            restoreDisplay?.invoke()
            cache.clear()
            ReaderOpenQaTrace.observeForQa(null)
        }
    }
}
