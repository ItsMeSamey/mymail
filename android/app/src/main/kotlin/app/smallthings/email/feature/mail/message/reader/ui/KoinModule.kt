package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.content.res.Configuration
import android.os.IBinder
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.annotation.MainThread
import androidx.recyclerview.widget.DiffUtil
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.android.common.view.ReaderQaObserver
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.feature.mail.message.export.MessageExporter
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory.PreparedReaderImagePolicy
import app.smallthings.email.legacy.mailstore.LocalFolder.ReaderBodyStamp
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.NativeReaderProjection
import app.smallthings.email.legacy.view.WebViewConfigProvider
import com.eygraber.uri.Uri
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.qualifier.named
import org.koin.dsl.module

val messageViewUiModule = module {
    single { LastSelectedFolderStore() }
    single { ConfirmedMessageExport(get(named("AppCoroutineScope")), get()) }
    factory {
        createMessageViewRecipientFormatter(
            contactNameProvider = get(),
            resources = get(),
            messageListPreferencesManager = get(),
        )
    }
}

internal class ConfirmedMessageExport(
    private val appScope: CoroutineScope,
    private val exporter: MessageExporter,
) {
    fun start(source: Uri, destination: Uri, onFailure: () -> Unit) {
        appScope.launch(Dispatchers.Main.immediate) {
            if (exporter.export(source, destination).isFailure) onFailure()
        }
    }
}

/** Immutable order, selection lookup and FragmentStateAdapter membership for one published mailbox. */
internal class MessageReaderMailbox private constructor(private val slots: ReaderPageSlots) {
    constructor(pages: List<MessageReaderPage>) : this(ReaderPageSlots.of(pages))

    val pages: List<MessageReaderPage> get() = slots
    // Two interleaved chains plus two bucket heads per row. The table is
    // private to this immutable publication; fragments never hold native handles.
    private val index = IntArray(Math.multiplyExact(slots.size, 4))
    private external fun chain(words: IntArray): Boolean

    init {
        if (slots.isNotEmpty()) {
            for (i in slots.indices) {
                index[2 * i] = slots.referenceAt(i).hashCode()
                index[2 * i + 1] = slots.idAt(i).hashCode()
            }
            MailNativeLibrary.load()
            check(chain(index))
        }
    }

    // Hashes select a bucket only. Compare the complete reference or entire
    // signed 64-bit ID, including synthetic standalone and replacement IDs.
    private inline fun find(column: Int, hash: Int, first: Boolean, matches: (Int) -> Boolean): Int {
        val size = slots.size
        if (size == 0) return -1
        val bucket = ((hash xor (hash ushr 16)) and Int.MAX_VALUE) % size
        var i = index[(size + bucket) * 2 + column] - 1
        var found = -1
        while (i >= 0) {
            if (matches(i)) {
                if (!first) return i
                found = i
            }
            i = index[i * 2 + column] - 1
        }
        return found
    }

    fun positionOf(reference: MessageReference): Int = find(0, reference.hashCode(), false) { slots.referenceAt(it) == reference }

    fun firstPositionOf(reference: MessageReference): Int = find(0, reference.hashCode(), true) { slots.referenceAt(it) == reference }

    fun page(reference: MessageReference): MessageReaderPage? = slots.getOrNull(positionOf(reference))
    fun referenceAtOrNull(index: Int): MessageReference? = if (index in slots.indices) slots.referenceAt(index) else null
    fun itemIdAt(index: Int): Long = slots.idAt(index)
    fun samePage(index: Int, other: MessageReaderMailbox, otherIndex: Int): Boolean = slots.samePage(index, other.slots, otherIndex)
    fun sameOrder(other: List<MessageReaderPage>): Boolean = slots.sameOrder(ReaderPageSlots.of(other))

    fun containsItem(id: Long): Boolean = find(1, id.hashCode(), false) { slots.idAt(it) == id } >= 0

    companion object {
        fun fromRows(rows: List<MessageListItem>) = MessageReaderMailbox(ReaderPageSlots.snapshot(rows))
        val EMPTY = MessageReaderMailbox(emptyList())
    }
}

/** Owned by a single pager view. All methods and the commit callback run on the owning UI thread. */
internal class MessageReaderPager(
    private val scope: CoroutineScope,
    private val fragmentIds: MessageReaderFragmentIds,
    initialReference: MessageReference,
    private val restoredPage: MessageReaderPage?,
    private val worker: CoroutineDispatcher = Dispatchers.Default,
    private val commit: (MessageReaderMailbox, Int, DiffUtil.DiffResult?) -> Unit,
) {
    private var selected = initialReference
    private var current = MessageReaderMailbox.EMPTY
    private var requested: MessageReaderMailbox? = null
    private var applied: MessageReaderMailbox? = null
    private var pending: Job? = null
    private var owner = 0L

    fun hasApplied(mailbox: MessageReaderMailbox): Boolean = requested === mailbox && applied === mailbox

    fun submit(mailbox: MessageReaderMailbox) {
        if (requested === mailbox) return
        requested = mailbox
        dispatch(reduce(ReaderPagerWire.SUBMIT))
    }

    fun select(reference: MessageReference) {
        if (selected == reference) return
        selected = reference
        dispatch(reduce(ReaderPagerWire.SELECT))
    }

    fun setScrolling(value: Boolean) = dispatch(reduce(if (value) ReaderPagerWire.DRAG else ReaderPagerWire.IDLE))
    fun close() = dispatch(reduce(ReaderPagerWire.CLOSE))

    // Only equality and ownership facts cross JNI. Rust owns the generation,
    // scroll barrier, outstanding worker ticket and disposition of its result.
    private fun reduce(event: Int, ticket: Long = 0L, idsCurrent: Boolean = true): Int {
        val source = requested
        val fresh = current === MessageReaderMailbox.EMPTY && restoredPage == null && fragmentIds.revision == 0L
        owner = ReaderPagerWire.step(owner, event, ticket, idsCurrent, source != null,
            source === applied, current === applied, fresh, fresh && source != null && source.positionOf(selected) >= 0)
        if (owner and ReaderPagerWire.FORGET != 0L) applied = null
        return owner.toInt() and ReaderPagerWire.EFFECT
    }

    private fun dispatch(effect: Int) {
        if (effect == ReaderPagerWire.IGNORE) return
        val ticket = owner ushr 8
        val previous = pending
        pending = null
        previous?.cancel()
        if (ticket != (owner ushr 8)) return
        when (effect) {
            ReaderPagerWire.RELEASE -> { requested = null; current = MessageReaderMailbox.EMPTY }
            ReaderPagerWire.MOUNT -> checkNotNull(requested).let { publish(it, it, selected, null) }
            ReaderPagerWire.DIRECT -> publish(checkNotNull(requested),
                MessageReaderMailbox(listOf(MessageReaderPage(selected, STANDALONE_MESSAGE_PAGE_ID))), selected, null)
            ReaderPagerWire.DIFF -> calculate(ticket, checkNotNull(requested), selected)
        }
    }

    private fun calculate(ticket: Long, mailbox: MessageReaderMailbox, reference: MessageReference) {
        val before = current
        val position = before.positionOf(reference)
        val retained = before.pages.getOrNull(position) ?: restoredPage
        val ids = fragmentIds.copyForUpdate()
        val revision = ids.revision
        // Install before starting: an immediate dispatcher may re-enter submit from commit.
        val task = scope.launch(start = CoroutineStart.LAZY) {
            val (next, diff) = withContext(worker) {
                // A flag-only refresh preserves the exact pager order and IDs.
                if (position >= 0 && before.sameOrder(mailbox.pages)) return@withContext before to null

                val selectedPages = readerPagesFor(
                    reference, retained, mailbox.pages,
                    previousPosition = position.takeIf { it >= 0 && before.pages.size > 1 },
                    position = mailbox.firstPositionOf(reference),
                )
                val pages = ids.resolve(selectedPages)
                ensureActive()
                if (before.sameOrder(pages)) return@withContext before to null

                val next = if (mailbox.sameOrder(pages)) mailbox else MessageReaderMailbox(pages)
                val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                    override fun getOldListSize() = before.pages.size
                    override fun getNewListSize() = next.pages.size
                    override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                        ensureActive()
                        return before.itemIdAt(oldItemPosition) == next.itemIdAt(newItemPosition)
                    }
                    override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                        before.samePage(oldItemPosition, next, newItemPosition)
                })
                next to diff
            }
            // The worker owns its ID copy. A neighbor fragment instantiated during the calculation
            // may have acquired an ID that the update would give to a different reference.
            val effect = reduce(ReaderPagerWire.RESULT, ticket, fragmentIds.revision == revision)
            if (effect == ReaderPagerWire.COMMIT) {
                pending = null
                if (ids.revision != revision) fragmentIds.adopt(ids)
                publish(mailbox, next, reference, diff)
            } else dispatch(effect)
        }
        pending = task
        task.start()
    }

    private fun publish(
        source: MessageReaderMailbox,
        next: MessageReaderMailbox,
        reference: MessageReference,
        diff: DiffUtil.DiffResult?,
    ) {
        applied = source
        if (current === next) return
        current = next
        commit(next, next.positionOf(reference), diff)
    }
}

/** Main-thread lease. A list press can transfer it once to the exact selected page. */
internal class PressedReaderDocument(
    private val pool: ReaderBodyPool,
    private val row: MessageListItem,
    private val generation: Long,
) : AutoCloseable {
    val reference = row.messageReference
    private val poolEpoch = pool.pressEpoch
    private var renderer: NativeMessageBodyView? = null
    private var policy: PreparedReaderImagePolicy? = null
    private var closed = false
    private var earlyBody: MessageContainerView? = null
    private var onEarlyRetired: (() -> Unit)? = null
    internal sealed interface AuthoredBody {
        data object Html : AuthoredBody
        data class AlternativeHtml(val stamp: ReaderBodyStamp) : AuthoredBody
    }
    private var authoredBody: AuthoredBody = AuthoredBody.Html
    private var authoredProjection: NativeReaderProjection? = null
    private var authoredWindow: PressWindow? = null
    val hasLease: Boolean get() = renderer != null || authoredProjection != null

    private class PressWindow(val root: View, val settings: WebViewConfigProvider, val config: WebViewConfig) {
        private val token: IBinder? = root.windowToken
        private val width = root.width
        private val height = root.height
        private val configuration = Configuration(root.resources.configuration)
        fun current() = token != null && root.isAttachedToWindow && root.windowToken === token &&
            width > 0 && height > 0 && width == root.width && height == root.height &&
            configuration == root.resources.configuration && config == settings.current()
    }

    suspend fun stageAuthored(host: FrameLayout, html: String, source: PreparedReaderImagePolicy,
                              config: WebViewConfigProvider, original: Boolean,
                              resolve: suspend (NativeReaderProjection) -> Boolean, eligible: () -> Boolean,
                              body: AuthoredBody = AuthoredBody.Html) {
        if (closed || !pool.hasReady || !eligible() || pool.pressEpoch != poolEpoch || !host.isAttachedToWindow ||
            html.length > 16384 || source.reference != reference || source.databaseId != row.databaseId ||
            source.generation != generation) return
        val window = PressWindow(host.rootView, config, config.current())
        val prepared = NativeReaderProjection.capture(host.context, html, host.context.nativeReaderPalette(), window.config.useDarkMode, original)
        if (!resolve(prepared) || closed || !pool.hasReady || !eligible() || pool.pressEpoch != poolEpoch ||
            !window.current() || ReaderHtmlCache.shared.currentGeneration() != generation) return
        policy = source
        authoredBody = body
        authoredProjection = prepared
        authoredWindow = window
        pool.pressedDocument = this
    }

    fun stage(host: FrameLayout, width: Int, height: Int, html: String, source: PreparedReaderImagePolicy,
              config: WebViewConfigProvider, originalColors: Boolean = false) {
        if (closed || renderer != null || pool.pressEpoch != poolEpoch || !host.isAttachedToWindow || width <= 0 || height <= 0 ||
            source.reference != reference || source.databaseId != row.databaseId || source.generation != generation ||
            source.hasExternalImages || ReaderHtmlCache.shared.currentGeneration() != generation) return
        val view = pool.acquireReady(host.context) ?: return
        renderer = view
        pool.pressedDocument = this
        policy = source
        try {
            val viewConfig = config.current()
            if (originalColors) view.configure(viewConfig, true) else view.configure(viewConfig)
            view.isFocusable = false
            view.isLongClickable = false
            view.isSaveEnabled = false
            view.visibility = View.INVISIBLE
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            host.addView(view, FrameLayout.LayoutParams(width, height))
            view.displayPreview(html) {}
        } catch (_: RuntimeException) {
            close()
        }
    }

    fun prepareSelectedLayout(
        destination: Context, window: android.os.IBinder?,
        message: LocalMessage, account: LegacyAccount, currentAccount: (PreparedReaderImagePolicy) -> LegacyAccount?,
        build: (pendingCommit: Boolean) -> MessageContainerView, laidOut: () -> Unit, retired: (MessageContainerView) -> Unit,
    ): Boolean {
        val source = policy ?: return false
        val view = renderer ?: return false
        if (ReaderBodyPool.from(destination) !== pool || window == null || view.windowToken !== window ||
            closed || earlyBody != null || pool.pressedDocument !== this || pool.pressEpoch != poolEpoch ||
            !view.hasPreview || !view.isAttachedToWindow || !view.isLaidOut || view.isLayoutRequested ||
            view.width <= 0 || !sameRoute(message) || message.databaseId != row.databaseId ||
            message.messagePartId != source.messagePartId || !message.isMimeType("text/plain") ||
            !message.isSet(Flag.X_DOWNLOADED_FULL) || message.hasAttachments() ||
            message.isSet(Flag.DELETED) || source.hasExternalImages || account !== row.account || currentAccount(source) !== account ||
            ReaderHtmlCache.shared.currentGeneration() != generation) return false

        val previous = view.parent as? ViewGroup ?: return false
        val body = build(view.committedPreview == null)
        earlyBody = body
        onEarlyRetired = { retired(body) }
        return try {
            previous.removeView(view)
            body.addView(view, 0, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            view.afterPreviewLayout { if (view.parent === body && !closed) laidOut() }
            true
        } catch (_: RuntimeException) {
            close()
            false
        }
    }

    // A plain list-stage lease has no user state after another renderer has presented this row.
    // A staged early reader parent may already own selection and scroll; only the invisible list stage qualifies.
    fun isUnusedListStage(current: MessageListItem, stage: View?): Boolean =
        stage != null && stage.visibility == View.INVISIBLE && !closed && earlyBody == null &&
            renderer?.parent === stage && pool.pressedDocument === this && pool.pressEpoch == poolEpoch &&
            current.account === row.account && current.messageReference == reference && current.databaseId == row.databaseId &&
            !current.isMessageEncrypted && !current.hasAttachments && generation == ReaderHtmlCache.shared.currentGeneration()

    private fun sameRoute(message: LocalMessage) = message.accountId == reference.accountId &&
        message.folder.databaseId == reference.folderId && message.uid == reference.uid

    fun takeSelected(
        target: ReaderBodyPool,
        context: Context,
        info: MessageViewInfo,
        selected: () -> Boolean,
        finalParent: MessageContainerView? = null,
        currentAccount: ((PreparedReaderImagePolicy) -> LegacyAccount?)? = null,
    ): NativeMessageBodyView? {
        val message = info.message as? LocalMessage ?: return null
        if (target !== pool || ReaderBodyPool.from(context) !== pool || pool.pressedDocument !== this ||
            pool.pressEpoch != poolEpoch || !selected() || !sameRoute(message)) return null

        val source = policy
        val authored = authoredProjection
        if (authored != null) {
            if (source == null || currentAccount?.invoke(source) !== row.account || authoredWindow?.current() != true ||
                message.databaseId != source.databaseId || message.messagePartId != source.messagePartId ||
                !matchesAuthoredBody(message, info) || !message.isSet(Flag.X_DOWNLOADED_FULL) ||
                message.isSet(Flag.DELETED) || message.hasAttachments() || info.isMessageIncomplete ||
                info.hasExternalImages != source.hasExternalImages || info.cryptoResultAnnotation != null || info.text !== authored.source ||
                ReaderHtmlCache.shared.currentGeneration() != generation) return null
            val spare = pool.acquireReady(context) ?: return null
            val body = pool.adoptReady(context, spare)
            if (body == null) pool.release(spare) else body.seedPressedProjection(authored)
            close()
            return body
        }
        val body = earlyBody
        val earlyView = renderer
        if (body != null && body === finalParent && earlyView != null && earlyView.parent === body && body.context === context) {
            val adopted = pool.adoptReady(context, earlyView, body) ?: return null
            closed = true
            pool.pressedDocument = null
            renderer = null
            earlyBody = null
            onEarlyRetired = null
            adopted.isFocusable = true
            return adopted
        }
        val view = detach() ?: return null
        val adopted = pool.adoptReady(context, view)
        if (adopted == null) pool.release(view)
        return adopted
    }

    private fun matchesAuthoredBody(message: LocalMessage, info: MessageViewInfo): Boolean =
        when (val body = authoredBody) {
            AuthoredBody.Html -> message.isMimeType("text/html")
            is AuthoredBody.AlternativeHtml -> message.isMimeType("multipart/alternative") &&
                info.hasReaderAlternativeProjection() && message.readerBodyStamp == body.stamp
        }

    private fun detach(): NativeMessageBodyView? {
        if (closed) return null
        closed = true
        authoredProjection = null
        authoredWindow = null
        authoredBody = AuthoredBody.Html
        if (pool.pressedDocument === this) pool.pressedDocument = null
        val view = renderer ?: return null
        renderer = null
        (view.parent as? ViewGroup)?.removeView(view)
        earlyBody = null
        onEarlyRetired?.invoke()
        onEarlyRetired = null
        view.isFocusable = true
        view.isLongClickable = true
        return view
    }

    override fun close() {
        detach()?.let(pool::release)
    }
}

/** Wire for the portable pager owner. All references remain private to the view. */
internal object ReaderPagerWire {
    init { MailNativeLibrary.load() }

    const val SUBMIT = 1
    const val SELECT = 2
    const val DRAG = 3
    const val IDLE = 4
    const val CLOSE = 5
    const val RESULT = 6
    const val EFFECT = 7
    const val FORGET = 8L
    const val IGNORE = 0
    const val MOUNT = 2
    const val DIRECT = 3
    const val DIFF = 4
    const val COMMIT = 5
    const val RELEASE = 6

    const val PROBE_Y = 1
    const val PROBE_X = 2
    const val BACK = 4
    const val FORWARD = 8

    external fun pane(event: Int, scroll: Int, ready: Boolean): Int
    external fun adjacent(selected: Int, count: Int, direction: Int): Int
    external fun direction(previous: Int, selected: Int, last: Int): Int
    external fun renewal(index: Int, offset: Int, selected: Int, neighbor: Int): Int
    external fun projection(length: Int, retained: Int, replacing: Boolean): Int
    external fun reuse(expected: Long, actual: Long, incomplete: Boolean, annotated: Boolean): Boolean

    external fun leases(closed: Boolean, accepting: Boolean, spare: Boolean, loans: Int, prediction: Boolean,
                        finishing: Boolean, destroyed: Boolean, localUnits: Int): Int

    external fun motion(dx: Float, dy: Float, slop: Int, body: Boolean, single: Boolean, rtl: Boolean, last: Int): Int
    external fun target(selected: Int, lower: Int, last: Int): Int
    external fun duration(dx: Int, width: Int, velocity: Int, scale: Float): Int
    external fun preview(left: Int, right: Int, last: Int): Int

    const val RETIRE_IDLE = 1
    const val QUEUE_IDLE = 2
    const val WARM_LIST = 3
    const val WARM_SWIPE = 4
    external fun idleStep(reader: Boolean, owned: Boolean, settled: Boolean, needed: Boolean, drain: Boolean): Int
    external fun idlePermits(current: Boolean, resumed: Boolean, trimmed: Boolean, touched: Boolean,
                             spent: Boolean, gesture: Boolean, capacity: Boolean, provision: Boolean): Boolean

    external fun step(owner: Long, event: Int, ticket: Long, idsCurrent: Boolean, requested: Boolean,
        applied: Boolean, exact: Boolean, fresh: Boolean, present: Boolean): Long

    external fun prepare(owner: Int, event: Int, matched: Int, neighbors: Int, listOwned: Boolean): Int
    external fun selectedPreparationV1(owner: Long, event: Int, ticket: Long, fact: Boolean): Long
    external fun pages(position: Int, previous: Int, standalone: Boolean, collisions: ByteArray?): IntArray?
}

/** Opt-in entry point for the companion instrumentation inside the isolated visual app. */
object ReaderRouteQaProbe {
    @JvmStatic
    @MainThread
    fun observe(observer: ReaderQaObserver?) = ReaderOpenQaTrace.observeForQa(observer)

    @JvmStatic
    @MainThread
    fun select(selection: Any?) = ReaderOpenQaTrace.setSelectionForQa(selection)
}
