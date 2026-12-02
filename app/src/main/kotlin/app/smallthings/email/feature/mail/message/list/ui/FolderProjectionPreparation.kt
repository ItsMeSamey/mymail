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
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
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
import smallthingz.ui.components.NativeColorScheme

/** Indices of already-published local rows; does not traverse the folder or request another page. */
internal fun folderProjectionPositions(count: Int, visible: List<Int>): List<Int> = buildSet {
    visible.asSequence().filter { it in 0 until count }.distinct().take(2).forEach(::add)
    for (position in 0 until minOf(8, count)) add(position)
    for (position in maxOf(0, count - 2) until count) add(position)
}.toList()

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
    private data class Style(val colors: NativeColorScheme, val config: WebViewConfig, val epoch: Long)
    private data class Folder(val account: String, val id: Long)
    private val completed = mutableSetOf<Candidate>()
    private val stored = mutableSetOf<Candidate>()
    private var previousFolders = emptySet<Folder>()
    private var plan = emptyList<Candidate>()
    private var style: Style? = null
    private var info: MessageListInfo? = null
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
    init {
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

    fun publish(value: MessageListInfo) {
        info = value
        schedule()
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
        val appearance = Style(list.context.nativeColorScheme(), settings.createForMessageView(),
            ReaderHtmlCache.shared.currentProjectionEpoch())
        val changed = plan != candidates || style != appearance
        if (!changed && (activeJob?.isActive == true || completed.containsAll(candidates))) return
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
        val reconcileFolders = previousFolders + folders
        plan = candidates
        style = appearance
        val quote = "--${list.context.packageName.replace('.', '-')}__blockquote-default-border-color"
        activeJob = scope.launch {
            if (!RenderedMessageCache.awaitEnabled()) return@launch
            val earlierWrites = stored.toList()
            val evicted = withContext(Dispatchers.IO) {
                for (folder in reconcileFolders) {
                    currentCoroutineContext().ensureActive()
                    val keep = candidates.filter { it.reference.accountId.toString() == folder.account && it.reference.folderId == folder.id }
                        .mapTo(mutableSetOf()) { ProjectionRecord.fileName(folder.account, folder.id, it.id, it.reference.uid) }
                    RenderedMessageCache.retainFolder(folder.account, folder.id, keep)
                }
                // Only revisit a previously validated write at a natural membership change. Quota
                // eviction cannot start a refill loop, and a filename never proves source validity.
                earlierWrites.filter { candidate ->
                    !RenderedMessageCache.hasRecord(candidate.reference.accountId.toString(),
                        candidate.reference.folderId, candidate.id, candidate.reference.uid)
                }
            }
            completed.removeAll(evicted.toSet())
            stored.removeAll(evicted.toSet())
            previousFolders = folders
            for (candidate in candidates) {
                if (candidate in completed) continue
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
        }
    }

    fun close() {
        interrupt()
        list.removeOnScrollListener(movement)
        list.removeOnItemTouchListener(input)
        info = null
    }
}
