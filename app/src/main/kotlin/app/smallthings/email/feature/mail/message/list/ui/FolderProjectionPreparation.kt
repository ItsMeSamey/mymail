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
internal fun folderProjectionPositions(count: Int, visible: List<Int>): List<Int> = buildSet {
    visible.asSequence().filter { it in 0 until count }.distinct().take(2).forEach(::add)
    for (position in 0 until minOf(8, count)) add(position)
    for (position in maxOf(0, count - 2) until count) add(position)
}.toList()

/** Includes a previously unavailable row when its first usable revision is published. */
internal fun <T> changedFolderProjectionRows(
    completed: Set<T>, previous: Map<T, String>, current: Map<T, String>,
): Set<T> = completed.filterTo(mutableSetOf()) { previous[it] != current[it] }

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
    private val completed = mutableSetOf<Candidate>()
    private val stored = mutableSetOf<Candidate>()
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
        completed.clear()
        stored.clear()
        schedule()
    }

    fun limitChanged(bytes: Long) {
        enabled = bytes > 0
        interrupt()
        completed.clear()
        stored.clear()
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
        val appearance = Style(list.context.nativeReaderPalette(), settings.createForMessageView(),
            ReaderHtmlCache.shared.currentProjectionEpoch())
        val changed = plan != candidates || style != appearance
        val version = publication
        if (!changed && (activeJob?.isActive == true || checkedPublication == version && completed.containsAll(candidates))) return
        activeJob?.cancel()
        if (style != appearance) {
            completed.clear()
            stored.clear()
        } else {
            val keep = candidates.toSet()
            completed.retainAll(keep)
            stored.retainAll(keep)
        }
        val folders = candidates.mapTo(mutableSetOf()) { Folder(it.reference.accountId.toString(), it.reference.folderId) }
        boundFolder?.let(folders::add)
        val reconcileFolders = previousFolders + folders
        plan = candidates
        style = appearance
        val quote = "--${list.context.packageName.replace('.', '-')}__blockquote-default-border-color"
        activeJob = scope.launch {
            if (!RenderedMessageCache.awaitEnabled()) return@launch
            val earlierWrites = stored.toList()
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
            val revised = changedFolderProjectionRows(completed, previousRevisions, latest)
            val prune = prunedPlan != candidates || previousFolders != folders || revised.isNotEmpty()
            val evicted = withContext(Dispatchers.IO) {
                for (folder in if (prune) reconcileFolders else emptySet()) {
                    currentCoroutineContext().ensureActive()
                    val keep = candidates.filter { it.reference.accountId.toString() == folder.account && it.reference.folderId == folder.id && it !in revised && it in latest }
                        .mapTo(mutableSetOf()) { ProjectionRecord.fileName(folder.account, folder.id, it.id, it.reference.uid) }
                    RenderedMessageCache.retainFolder(folder.account, folder.id, keep)
                }
                // Only revisit a previously validated write at a natural membership change. Quota
                // eviction cannot start a refill loop, and a filename never proves source validity.
                earlierWrites.filter { candidate ->
                    changed &&
                    !RenderedMessageCache.hasRecord(candidate.reference.accountId.toString(),
                        candidate.reference.folderId, candidate.id, candidate.reference.uid)
                }
            }
            val refresh = revised + evicted
            completed.removeAll(refresh)
            stored.removeAll(refresh)
            revisions = latest
            checkedPublication = version
            previousFolders = folders
            prunedPlan = candidates
            for (candidate in candidates) {
                if (candidate in completed) continue
                if (candidate !in latest) { completed.add(candidate); continue }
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
                if (wrote) stored.add(candidate)
                completed.add(candidate)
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
