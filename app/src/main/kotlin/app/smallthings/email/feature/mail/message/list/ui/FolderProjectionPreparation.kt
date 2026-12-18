package app.smallthings.email.legacy.ui.messagelist

import android.os.Looper
import android.os.MessageQueue
import android.view.MotionEvent
import androidx.core.view.OneShotPreDrawListener
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.compat.html.cleaner.ProjectionRecord
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.html.cleaner.RenderedMessageCache
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory
import app.smallthings.email.legacy.ui.messageview.ReaderColorChoices
import app.smallthings.email.legacy.view.WebViewConfigProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.smallthingz.ui.NativeReaderPalette

/** Indices of already-published local rows; does not traverse the folder or request another page. */
internal fun folderProjectionPositions(count: Int, visible: List<Int>): List<Int> {
    val top = if (visible.size <= 2) visible else visible.asSequence().filter { it in 0 until count }.distinct().take(2).toList()
    return InboxLoading.projectionSlotsV1(count, top.getOrNull(0) ?: -1, top.getOrNull(1) ?: -1).asList()
}

internal inline fun <T> List<T>.projectionMask(predicate: (T) -> Boolean): Int =
    foldIndexed(0) { index, mask, row -> if (predicate(row)) mask or (1 shl index) else mask }

internal class FolderProjectionPreparation(
    private val list: RecyclerView,
    private val activity: FragmentActivity,
    private val scope: CoroutineScope,
    private val loader: MessageLoaderHelperFactory,
    private val settings: WebViewConfigProvider,
    private val permitted: () -> Boolean,
) {
    private data class Candidate(
        val reference: MessageReference, val id: Long, val account: LegacyAccount,
        val internalDate: Long, val original: Boolean,
    )
    private data class Style(val colors: NativeReaderPalette, val config: WebViewConfig, val epoch: Long)
    private data class Folder(val account: String, val id: Long)
    // At most twelve distinct candidates. Bits 0..11 report visits, 12..23 actual writes.
    private var slots = emptyList<Candidate>()
    private var ledger = 0
    private var previousFolders = emptySet<Folder>()
    private var prunedPlan: List<Candidate>? = null
    private var plan = emptyList<Candidate>()
    private var style: Style? = null
    private var info: MessageListInfo? = null
    private var publication = 0L
    private var checkedPublication = -1L
    private var boundFolder: Folder? = null
    private var revisions = emptyMap<Candidate, String>()
    private var enabled = false
    private var activeJob: Job? = null
    private var draw: OneShotPreDrawListener? = null
    private var idle: MessageQueue.IdleHandler? = null
    private var touched = false
    private val choices = ViewModelProvider(activity)[ReaderColorChoices::class.java]

    private val movement = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(view: RecyclerView, state: Int) {
            if (state == RecyclerView.SCROLL_STATE_IDLE) schedule() else interrupt()
        }
        override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) {
            if (dx != 0 || dy != 0) {
                interrupt()
                if (view.scrollState == RecyclerView.SCROLL_STATE_IDLE) schedule()
            }
        }
    }
    private val input = object : RecyclerView.SimpleOnItemTouchListener() {
        override fun onInterceptTouchEvent(view: RecyclerView, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { touched = true; interrupt() }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> { touched = false; schedule() }
            }
            return false
        }
    }
    private val focus = android.view.ViewTreeObserver.OnWindowFocusChangeListener { focused ->
        if (focused) schedule() else ownerLost()
    }
    init {
        list.viewTreeObserver.addOnWindowFocusChangeListener(focus)
        list.addOnScrollListener(movement)
        list.addOnItemTouchListener(input)
    }

    fun resume() {
        // Source revisions may have changed while this activity was not presenting this mailbox.
        ledger = 0
        schedule()
    }

    fun limitChanged(bytes: Long) {
        enabled = bytes > 0
        interrupt()
        ledger = 0
        if (enabled) schedule()
    }

    fun publish(value: MessageListInfo, account: String?, folder: Long?) {
        if (info !== value) publication++
        boundFolder = if (account != null && folder != null) Folder(account, folder) else null
        info = value
        schedule()
    }

    fun ownerLost() {
        touched = false
        interrupt()
    }

    fun interrupt() {
        activeJob?.cancel()
        activeJob = null
        draw?.removeListener()
        draw = null
        idle?.let { Looper.myQueue().removeIdleHandler(it) }
        idle = null
    }

    private fun ready() = enabled && !touched && permitted() && list.isShown && list.hasWindowFocus() &&
        list.scrollState == RecyclerView.SCROLL_STATE_IDLE

    fun schedule() {
        if (!ready() || info == null || draw != null || idle != null) return
        draw = OneShotPreDrawListener.add(list) {
            draw = null
            if (ready()) {
                idle = MessageQueue.IdleHandler {
                    idle = null
                    if (ready()) reconcile()
                    false
                }.also { Looper.myQueue().addIdleHandler(it) }
            }
        }
        list.postInvalidateOnAnimation()
    }

    private fun reconcile() {
        val current = info ?: return
        val adapter = list.adapter as? MessageListAdapter ?: return
        val center = list.height / 2
        val visible = (0 until list.childCount).asSequence().map(list::getChildAt)
            .filter { it.isShown && it.bottom > 0 && it.top < list.height }
            .sortedBy { kotlin.math.abs((it.top + it.bottom) / 2 - center) }
            .mapNotNull { child ->
                val holder = list.getChildViewHolder(child)
                if (holder.bindingAdapter !== adapter || holder.bindingAdapterPosition == RecyclerView.NO_POSITION) null
                else adapter.getItemById(holder.itemId)?.let { current.readerMailbox.positionOf(it.messageReference) }
            }.take(2).toList()
        val rows = current.messageListItems
        val candidates = folderProjectionPositions(rows.size, visible).mapNotNull { position ->
            val row = rows[position]
            if (row.databaseId <= 0 || row.threadCount > 1 || row.hasAttachments || row.isMessageEncrypted ||
                row.isInOutbox || row.folderId == row.account.draftsFolderId || row.account.isOpenPgpProviderConfigured()) null
            else Candidate(row.messageReference, row.databaseId, row.account, row.internalDate, choices.usesOriginal(row.messageReference))
        }
        val appearance = Style(list.context.nativeReaderPalette(), settings.current(),
            ReaderHtmlCache.shared.currentProjectionEpoch())
        val sameList = plan == candidates
        val sameStyle = style == appearance
        val version = publication
        val next = candidates.distinct()
        val mapping = next.foldIndexed(0L) { i, packed, row ->
            val prior = if (sameList) i else slots.indexOf(row)
            packed or ((prior + 1).toLong() shl (i * 4))
        }
        val admitted = InboxLoading.projectionBindV1(ledger, next.size, mapping, sameList, sameStyle,
            activeJob?.isActive == true, checkedPublication == version)
        if (admitted < 0) return
        activeJob?.cancel()
        slots = next
        ledger = admitted
        val folders = candidates.mapTo(mutableSetOf()) { Folder(it.reference.accountId.toString(), it.reference.folderId) }
        boundFolder?.let(folders::add)
        val reconcileFolders = previousFolders + folders
        plan = candidates
        style = appearance
        val quote = "--${list.context.packageName.replace('.', '-')}__blockquote-default-border-color"
        activeJob = scope.launch {
            if (!RenderedMessageCache.awaitEnabled()) return@launch
            val earlier = ledger
            val previousRevisions = revisions
            val latest = withContext<Map<Candidate, String>?>(Dispatchers.IO) {
                val result = mutableMapOf<Candidate, String>()
                for ((group, groupRows) in candidates.groupBy { it.reference.accountId to it.reference.folderId }) {
                    currentCoroutineContext().ensureActive()
                    val actual = try {
                        loader.folderProjectionRevisions(group.first, group.second, groupRows.map { it.id })
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        return@withContext null
                    }
                    for (row in groupRows) actual[row.id]?.let { result[row] = it }
                }
                result
            } ?: return@launch
            val available = next.projectionMask { it in latest }
            val inspection = InboxLoading.projectionInspectV1(
                ledger, earlier, available, next.projectionMask { previousRevisions[it] != latest[it] },
                !sameList || !sameStyle, prunedPlan != candidates || previousFolders != folders,
            )
            if (inspection < 0) return@launch
            val keep = inspection.toInt() and 0xfff
            val probe = (inspection ushr 12).toInt() and 0xfff
            val revised = (inspection ushr 24).toInt() and 0xfff
            val prune = (inspection ushr 36) != 0L
            val evicted = withContext(Dispatchers.IO) {
                for (folder in if (prune) reconcileFolders else emptySet()) {
                    currentCoroutineContext().ensureActive()
                    val names = next.filterIndexed { index, row ->
                        keep and (1 shl index) != 0 && row.reference.accountId.toString() == folder.account &&
                            row.reference.folderId == folder.id
                    }.mapTo(mutableSetOf()) { ProjectionRecord.fileName(folder.account, folder.id, it.id, it.reference.uid) }
                    RenderedMessageCache.retainFolder(folder.account, folder.id, names)
                }
                next.foldIndexed(0) { i, missing, row ->
                    val bit = 1 shl i
                    if (probe and bit == 0 || RenderedMessageCache.hasRecord(row.reference.accountId.toString(),
                            row.reference.folderId, row.id, row.reference.uid)) missing else missing or bit
                }
            }
            val refreshed = InboxLoading.projectionRefreshV1(ledger, revised, evicted)
            if (refreshed < 0) return@launch
            ledger = refreshed
            revisions = latest
            checkedPublication = version
            previousFolders = folders
            prunedPlan = candidates
            for ((index, candidate) in next.withIndex()) {
                val bit = 1 shl index
                if (ledger and bit != 0) continue
                if (available and bit == 0) { ledger = ledger or bit; continue }
                val job = coroutineContext[Job] ?: return@launch
                val wrote = withContext(Dispatchers.IO) {
                    fun eligible() = job.isActive && RenderedMessageCache.enabled &&
                        ReaderHtmlCache.shared.currentProjectionEpoch() == appearance.epoch
                    if (!eligible()) return@withContext false
                    try {
                        loader.prepareFolderProjection(candidate.reference, candidate.id, candidate.account,
                            appearance.epoch, appearance.colors, appearance.config, quote, candidate.original, ::eligible)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Selection can load the current MIME independently.
                        false
                    } catch (_: LinkageError) {
                        // Native projection is unavailable on this installation.
                        false
                    }
                }
                ledger = ledger or bit or (if (wrote) bit shl 12 else 0)
            }
            if (version != publication) schedule()
        }
    }

    fun close() {
        interrupt()
        if (list.viewTreeObserver.isAlive) list.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
        list.removeOnScrollListener(movement)
        list.removeOnItemTouchListener(input)
        info = null
    }
}
