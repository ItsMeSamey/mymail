package app.smallthings.email.legacy.ui.messageview

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.MutableContextWrapper
import android.os.Bundle
import android.os.CancellationSignal
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.ui.messagelist.MessageListInfo
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.legacy.view.ExtendedMessageDocument
import app.smallthings.email.legacy.view.ExtendedMessageView
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.NativeReaderProjection
import app.smallthings.email.legacy.view.ReaderImageResolver
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.smallthingz.ui.NativeReaderPalette

// Mailbox IDs combine account bits with a positive database ID. Reserve zero for a direct reader page.
internal const val STANDALONE_MESSAGE_PAGE_ID = 0L

internal data class MessageReaderPage(val reference: MessageReference, val itemId: Long)

/** Immutable adapter slots. A published list retains keys and primitive IDs, not a second page object per row. */
internal abstract class ReaderPageSlots : AbstractList<MessageReaderPage>(), RandomAccess {
    abstract fun referenceAt(index: Int): MessageReference
    abstract fun idAt(index: Int): Long
    override fun get(index: Int) = MessageReaderPage(referenceAt(index), idAt(index))

    fun samePage(index: Int, other: ReaderPageSlots, otherIndex: Int): Boolean =
        idAt(index) == other.idAt(otherIndex) && referenceAt(index) == other.referenceAt(otherIndex)

    fun sameOrder(other: ReaderPageSlots): Boolean {
        if (this === other) return true
        if (size != other.size) return false
        for (i in indices) if (!samePage(i, other, i)) return false
        return true
    }

    fun reorder(order: IntArray, pinned: MessageReaderPage): ReaderPageSlots {
        val base = this
        return object : ReaderPageSlots() {
            override val size = order.size
            override fun referenceAt(index: Int): MessageReference {
                val source = order[index]
                return if (source == -1) pinned.reference else base.referenceAt(source)
            }
            override fun idAt(index: Int): Long {
                val source = order[index]
                return if (source == -1) pinned.itemId else base.idAt(source)
            }
            override fun get(index: Int): MessageReaderPage {
                val source = order[index]
                return if (source == -1) pinned else base[source]
            }
        }
    }

    fun withIds(ids: LongArray): ReaderPageSlots {
        val base = this
        return object : ReaderPageSlots() {
            override val size = ids.size
            override fun referenceAt(index: Int) = base.referenceAt(index)
            override fun idAt(index: Int) = ids[index]
        }
    }

    companion object {
        fun snapshot(rows: List<MessageListItem>): ReaderPageSlots {
            val ids = LongArray(rows.size)
            val iterator = rows.iterator()
            val refs = Array(rows.size) { index ->
                val row = iterator.next()
                ids[index] = row.uniqueId
                row.messageReference
            }
            return object : ReaderPageSlots() {
                override val size = ids.size
                override fun referenceAt(index: Int) = refs[index]
                override fun idAt(index: Int) = ids[index]
            }
        }

        fun of(pages: List<MessageReaderPage>): ReaderPageSlots = pages as? ReaderPageSlots ?: object : ReaderPageSlots() {
            override val size = pages.size
            override fun referenceAt(index: Int) = pages[index].reference
            override fun idAt(index: Int) = pages[index].itemId
            override fun get(index: Int) = pages[index]
        }
    }
}

/** An existing pager fragment always keeps the message reference in its creation arguments. */
internal class MessageReaderFragmentIds {
    private var owners = mutableMapOf<Long, MessageReference>()
    private var ids = mutableMapOf<MessageReference, Long>()
    private var nextReplacement = -2L // RecyclerView reserves -1.
    var revision = 0L
        private set

    // Copy only identities handed to FragmentStateAdapter or reserved after a UID remap.
    fun copyForUpdate() = MessageReaderFragmentIds().also { copy ->
        copy.owners.putAll(owners)
        copy.ids.putAll(ids)
        copy.nextReplacement = nextReplacement
        copy.revision = revision
    }

    fun adopt(update: MessageReaderFragmentIds) {
        owners = update.owners
        ids = update.ids
        nextReplacement = update.nextReplacement
        revision = update.revision
    }

    fun remember(page: MessageReaderPage) {
        if (ids[page.reference] == page.itemId) return
        revision++
        owners[page.itemId] = page.reference
        ids[page.reference] = page.itemId
    }

    fun resolve(pages: List<MessageReaderPage>): List<MessageReaderPage> {
        if (owners.isEmpty()) return pages
        val slots = ReaderPageSlots.of(pages)
        var edited: LongArray? = null
        for (index in slots.indices) {
            val reference = slots.referenceAt(index)
            val id = slots.idAt(index)
            val known = ids[reference]
            val replacement = when {
                known != null && known == id -> continue
                known != null -> known
                id !in owners -> continue
                else -> {
                    while (nextReplacement in owners || slots.indices.any { slots.idAt(it) == nextReplacement }) nextReplacement--
                    (nextReplacement--).also { remember(MessageReaderPage(reference, it)) }
                }
            }
            if (edited == null) edited = LongArray(slots.size) { slots.idAt(it) }
            edited[index] = replacement
        }
        return edited?.let(slots::withIds) ?: pages
    }
}

internal fun readerPagesFor(
    reference: MessageReference,
    previousPage: MessageReaderPage?,
    mailboxPages: List<MessageReaderPage>,
    previousPosition: Int? = null,
    position: Int = mailboxPages.indexOfFirst { it.reference == reference },
): List<MessageReaderPage> {
    val retainedPage = previousPage?.takeIf { it.reference == reference }
    val slots = ReaderPageSlots.of(mailboxPages)
    // The common, unchanged binding needs no per-page materialization.
    val samePage = retainedPage != null && position in slots.indices &&
        slots.idAt(position) == retainedPage.itemId && slots.referenceAt(position) == retainedPage.reference
    val collisions = if (retainedPage == null || samePage ||
        position < 0 && previousPosition == null && retainedPage.itemId == STANDALONE_MESSAGE_PAGE_ID) null
        else ByteArray(slots.size) { i ->
            ((if (slots.idAt(i) == retainedPage.itemId) 1 else 0) or
                (if (slots.referenceAt(i) == reference) 2 else 0)).toByte()
        }
    val order = ReaderPagerWire.pages(position, previousPosition ?: Int.MIN_VALUE,
        retainedPage?.itemId == STANDALONE_MESSAGE_PAGE_ID, collisions) ?: return mailboxPages
    val pinned = retainedPage ?: MessageReaderPage(reference, STANDALONE_MESSAGE_PAGE_ID)
    return slots.reorder(order, pinned)
}

internal data class ReaderLoadingHeader(val subject: String?, val correspondent: String)

/** The exact single-message row supplies both labels. No body or thread summary is exposed. */
internal fun MessageListInfo.loadingHeader(reference: MessageReference): ReaderLoadingHeader? {
    val row = messageListItems.getOrNull(readerMailbox.positionOf(reference)) ?: return null
    if (row.messageReference != reference || row.threadCount > 1) return null
    val correspondent = row.displayName.toString()
    if (row.subject.isNullOrEmpty() && correspondent.isBlank()) return null
    return ReaderLoadingHeader(row.subject, correspondent)
}

/** ViewPager2 supplies the lower of the two partially visible positions, independent of layout direction. */
internal fun readerDragTarget(selected: Int, lowerVisible: Int, last: Int = -1): Int? =
    ReaderPagerWire.target(selected, lowerVisible, last).takeIf { it >= 0 }

/** Print and display use the same inert HTML and image consent policy. */
internal class NativeMessagePrintAdapter(
    private val context: Context,
    private val name: String,
    private val html: String,
    private val attachments: AttachmentResolver?,
    private val remote: ReaderImageResolver?,
) : PrintDocumentAdapter() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var layoutJob: Job? = null
    private var extendedView: ExtendedMessageView? = null
    private var extendedPrinter: PrintDocumentAdapter? = null

    override fun onLayout(oldAttributes: PrintAttributes?, newAttributes: PrintAttributes,
        cancellationSignal: CancellationSignal, callback: LayoutResultCallback, extras: Bundle?) {
        layoutJob?.cancel()
        extendedPrinter?.let {
            it.onLayout(oldAttributes, newAttributes, cancellationSignal, callback, extras)
            return
        }
        extendedView?.retireDocument()
        extendedView = null
        val job = scope.launch {
            try {
                val document = withContext(Dispatchers.Default) {
                    ExtendedMessageDocument.prepare(html) { ensureActive() }
                }
                ensureActive()
                if (cancellationSignal.isCanceled) throw CancellationException()
                suspendCancellableCoroutine<Unit> { ready ->
                    val view = ExtendedMessageView(context, document, WebViewConfig(false, true, 100),
                        attachments, remote, remote != null, {}, {}, forPrint = true) { error ->
                        if (ready.isActive) {
                            if (error == null) ready.resume(Unit) else ready.resumeWithException(error)
                        }
                    }
                    extendedView = view
                    ready.invokeOnCancellation {
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            if (extendedView === view && extendedPrinter == null) {
                                extendedView = null
                                view.retireDocument()
                            }
                        }
                    }
                    view.loadDocument()
                }
                ensureActive()
                if (cancellationSignal.isCanceled) throw CancellationException()
                val printer = checkNotNull(extendedView).createPrintDocumentAdapter(name)
                extendedPrinter = printer
                printer.onStart()
                printer.onLayout(oldAttributes, newAttributes, cancellationSignal, callback, extras)
            } catch (_: CancellationException) {
                callback.onLayoutCancelled()
            } catch (failure: Exception) {
                callback.onLayoutFailed(failure.localizedMessage)
            }
        }
        layoutJob = job
        cancellationSignal.setOnCancelListener { job.cancel() }
    }

    override fun onWrite(pages: Array<out PageRange>, destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal, callback: WriteResultCallback) {
        extendedPrinter?.let {
            it.onWrite(pages, destination, cancellationSignal, callback)
            return
        }
        if (cancellationSignal.isCanceled) callback.onWriteCancelled() else callback.onWriteFailed(null)
    }

    override fun onFinish() {
        scope.cancel()
        remote?.retire()
        extendedPrinter?.onFinish()
        extendedPrinter = null
        extendedView?.retireDocument()
        extendedView = null
        super.onFinish()
    }
}

/** An activity owns at most one spare renderer. Visible pager pages always have exclusive views. */
class ReaderBodyPool(private val activity: Activity) : AutoCloseable {
    interface Owner {
        val readerBodyPool: ReaderBodyPool
    }

    private var spare: NativeMessageBodyView? = null
    // One weak registry for both ownership and the generation of each lease.
    private val loans = WeakHashMap<NativeMessageBodyView, Long>()
    private val checkedOut = loans.keys
    private var prediction: WeakReference<NativeMessageBodyView>? = null
    internal var pressedDocument: PressedReaderDocument? = null
    internal var pressEpoch = 0L
        private set
    private var closed = false
    private var provisioning = false
    private var acceptReturns = true

    private fun allows(mask: Int, localUnits: Int = -1) = ReaderPagerWire.leases(
        closed, acceptReturns, spare != null, checkedOut.size, prediction?.get() != null,
        activity.isFinishing, activity.isDestroyed, localUnits,
    ) and mask != 0

    internal val hasReady get() = allows(BORROW)
    internal val canWarmForSwipe get() = !provisioning && allows(SWIPE)
    internal val canPrepareSwipe get() = !provisioning && allows(BORROW or SWIPE)
    internal fun warmMeasured(localUnits: Int) = provision(MOUNT, localUnits)

    internal fun warmForSwipe() = provision(SWIPE)

    // Platform construction, reparenting and QA observers can all call back synchronously.
    // Nested visible checkouts remain valid but cannot start another speculative allocation.
    private inline fun <T> reserving(block: () -> T): T {
        val previous = provisioning
        provisioning = true
        return try { block() } finally { provisioning = previous }
    }

    private fun mayKeepSpare() = activity !is LifecycleOwner || activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    fun warm() = provision(WARM)

    private fun provision(mask: Int, units: Int = -1) {
        val epoch = pressEpoch
        fun admitted() = epoch == pressEpoch && allows(mask, units) && mayKeepSpare()
        if (provisioning || !admitted()) return
        reserving {
            if (mask == SWIPE) {
                ReaderOpenQaTrace.markContext("reader-idle-spare-start")
                if (!admitted()) return
            }
            acceptReturns = true
            ReaderOpenQaTrace.markContext("spare-warm-start")
            if (!admitted()) return
            val candidate = newView(activity)
            if (!admitted()) return candidate.retire()
            spare = candidate
            ReaderOpenQaTrace.markContext("spare-warm-dispatched")
            if (mask == SWIPE) ReaderOpenQaTrace.markContext("reader-idle-spare-dispatched")
        }
    }

    internal fun acquire(context: Context): NativeMessageBodyView {
        acceptReturns = !closed
        takeReadySpare(context)?.let { return it }
        val epoch = pressEpoch
        return reserving {
            ReaderOpenQaTrace.markContext("renderer-new-start")
            newView(context).also {
                loans[it] = epoch
                ReaderOpenQaTrace.markContext("renderer-new-ready")
            }
        }
    }

    /** Exclusive, detached lease for prediction. Detach before release, just like a visible page. */
    internal fun acquireReady(context: Context): NativeMessageBodyView? {
        if (!hasReady) return null
        return takeReadySpare(context)?.apply {
            if (loans[this] != pressEpoch || prediction?.get() != null || activity.isFinishing || activity.isDestroyed) {
                this@ReaderBodyPool.release(this)
                return null
            }
            prediction = WeakReference(this)
            visibility = View.INVISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
    }

    /** The selecting page has separately verified message, source and policy before this transfer. */
    internal fun adoptReady(
        context: Context,
        renderer: NativeMessageBodyView,
        finalParent: MessageContainerView? = null,
    ): NativeMessageBodyView? {
        if (prediction?.get() !== renderer || renderer.parent !== finalParent || loans[renderer] != pressEpoch ||
            !allows(ADOPT) || from(context) !== this) return null
        prediction = null
        renderer.retireForSelected()
        renderer.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        (renderer.context as MutableContextWrapper).baseContext = context
        return renderer
    }

    private fun takeReadySpare(context: Context): NativeMessageBodyView? {
        if (closed) return null
        val idle = spare ?: return null
        spare = null
        loans[idle] = pressEpoch
        // Reserve the slot before any trace, parent or wrapper can synchronously call back.
        // A trim in one of those callbacks must not restamp this checkout.
        reserving {
            ReaderOpenQaTrace.markContext("renderer-acquired-spare")
            (idle.parent as? ViewGroup)?.removeView(idle)
            (idle.context as MutableContextWrapper).baseContext = context
        }
        return idle
    }

    private fun newView(context: Context) = NativeMessageBodyView(MutableContextWrapper(context))

    internal fun release(view: NativeMessageBodyView) {
        val epoch = loans.remove(view) ?: return
        if (prediction?.get() === view) prediction = null
        // Clearing children or detaching may synchronously ask for another warmup.
        reserving {
            view.retire()
            (view.parent as? ViewGroup)?.removeView(view)
        }
        // A new foreground checkout can reopen returns after trim, but not for an old view.
        if (provisioning || epoch != pressEpoch || !allows(RETURN) || !mayKeepSpare()) return
        (view.context as MutableContextWrapper).baseContext = activity
        view.id = View.NO_ID
        spare = view
    }

    fun trim() {
        pressEpoch++
        acceptReturns = false
        prediction = null
        val idle = spare
        spare = null
        pressedDocument?.close()
        idle?.retire()
    }

    override fun close() {
        closed = true
        trim()
    }

    internal companion object {
        private const val BORROW = 1
        private const val SWIPE = 2
        private const val WARM = 4
        private const val RETURN = 8
        private const val ADOPT = 16
        private const val MOUNT = 32
        fun from(context: Context): ReaderBodyPool? {
            var current = context
            while (current is ContextWrapper) {
                if (current is Owner) return current.readerBodyPool
                val base = current.baseContext
                if (base === current) break
                current = base
            }
            return null
        }
    }
}

/** One actual selection. Pure color projection can overlap page setup after the envelope is published. */
internal class SelectedReaderTheme(
    val reference: MessageReference,
    private val generation: Long,
    private val trace: ReaderOpenQaTrace.Trace?,
) {
    private class Appearance(
        val window: IBinder,
        val colors: NativeReaderPalette,
        val dark: Boolean,
        val quote: String,
        val original: Boolean,
    )
    @Volatile private var appearance: Appearance? = null
    private var prepared: Pair<MessageViewInfo, NativeReaderProjection>? = null

    fun capture(context: Context, window: IBinder, original: Boolean) {
        val quote = "--${context.packageName.replace('.', '-')}__blockquote-default-border-color"
        appearance = Appearance(window, context.nativeReaderPalette(), context.nativeThemeIsDark(), quote, original)
    }

    fun matches(window: IBinder, projection: NativeReaderProjection): Boolean = appearance?.let {
        it.window === window && it.colors == projection.colors && it.dark == projection.dark && it.original == projection.originalColors
    } == true && generation == ReaderHtmlCache.shared.currentGeneration()

    fun prepare(info: MessageViewInfo) {
        val settings = appearance ?: return
        val source = info.text ?: return
        if (source.length > 16_384 || generation != ReaderHtmlCache.shared.currentGeneration()) return
        val projection = NativeReaderProjection(source, settings.colors, settings.dark, settings.quote, settings.original)
        // Only immutable sanitized text is used after the message itself has been delivered.
        val length = try {
            projection.layoutSource().length
        } catch (_: RuntimeException) {
            return
        } catch (_: LinkageError) {
            return
        }
        synchronized(this) {
            if (length <= 48 * 1024 && appearance === settings && generation == ReaderHtmlCache.shared.currentGeneration()) {
                prepared = info to projection
                trace?.mark("selected-theme-prepared")
            }
        }
    }

    @Synchronized fun take(info: MessageViewInfo, window: IBinder?): NativeReaderProjection? {
        val result = prepared
        val accepted = result?.takeIf { it.first === info && window != null && appearance?.window === window &&
            generation == ReaderHtmlCache.shared.currentGeneration() }?.second
        close()
        if (accepted != null) trace?.mark("selected-theme-offered")
        return accepted
    }

    @Synchronized fun close() {
        appearance = null
        prepared = null
    }
}
