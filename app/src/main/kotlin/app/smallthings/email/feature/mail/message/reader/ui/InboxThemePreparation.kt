package app.smallthings.email.legacy.ui.messageview

import android.graphics.Rect
import android.os.IBinder
import android.view.MotionEvent
import android.view.View
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory
import app.smallthings.email.legacy.mailstore.LocalFolder.ReaderBodyStamp
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.ui.messagelist.MessageListAdapter
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.legacy.view.NativeReaderProjection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class InboxReaderTheme(
    val reference: MessageReference,
    private val account: LegacyAccount,
    private val databaseId: Long,
    private val stamp: ReaderBodyStamp,
    private val generation: Long,
    private val window: IBinder,
    private val projection: NativeReaderProjection,
) {
    fun coversPress(item: MessageListItem, token: IBinder?): Boolean =
        token === window && item.account === account && item.databaseId == databaseId &&
            generation == ReaderHtmlCache.shared.currentGeneration()

    fun matchesSelected(body: app.smallthings.email.legacy.activity.SelectedReaderBody, theme: SelectedReaderTheme): Boolean =
        body.matchesAuthored(account, stamp, projection.source) && theme.matches(window, projection)

    fun take(info: MessageViewInfo, current: LegacyAccount, token: IBinder?,
        mark: ((String) -> Unit)? = null): NativeReaderProjection? {
        val message = info.message as? LocalMessage ?: return null
        if (token !== window) { mark?.invoke("selected-inbox-window-miss"); return null }
        if (stamp != message.readerBodyStamp) { mark?.invoke("selected-inbox-stamp-miss"); return null }
        if (info.text !== projection.source) { mark?.invoke("selected-inbox-source-miss"); return null }
        return projection.takeIf {
            current === account && current.isFinishedSetup && !current.isOpenPgpProviderConfigured() &&
                reference == message.makeMessageReference() &&
                ReaderHtmlCache.shared.currentGeneration() == generation &&
                !info.isMessageIncomplete && info.cryptoResultAnnotation == null && info.attachments.isNullOrEmpty() &&
                message.isSet(Flag.X_DOWNLOADED_FULL) && !message.isSet(Flag.DELETED) && !message.isSet(Flag.DRAFT)
        }
    }
}

/** One already admitted, drawn Inbox. Never re-enroll rows when the user scrolls or a result is replaced. */
internal class InboxThemePreparation {
    private var list: RecyclerView? = null
    private var job: Job? = null
    private val ready = mutableMapOf<MessageReference, InboxReaderTheme>()
    private val movement = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(view: RecyclerView, state: Int) {
            if (state != RecyclerView.SCROLL_STATE_IDLE) cancelExcept(null)
        }

        override fun onScrolled(view: RecyclerView, dx: Int, dy: Int) {
            if (dx != 0 || dy != 0) cancelExcept(null)
        }
    }
    private val touch = object : RecyclerView.SimpleOnItemTouchListener() {
        override fun onInterceptTouchEvent(view: RecyclerView, event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                val row = view.findChildViewUnder(event.x, event.y)?.let { child -> row(view, child) }
                cancelExcept(row?.messageReference)
            }
            return false
        }
    }
    private val attached = object : View.OnAttachStateChangeListener {
        override fun onViewDetachedFromWindow(view: View) { clear() }
        override fun onViewAttachedToWindow(view: View) = Unit
    }

    private fun row(list: RecyclerView, child: View): MessageListItem? {
        val adapter = list.adapter as? MessageListAdapter ?: return null
        val holder = list.getChildViewHolder(child)
        if (holder.bindingAdapter !== adapter || holder.bindingAdapterPosition == RecyclerView.NO_POSITION) return null
        return adapter.getItemById(holder.itemId)
    }

    fun start(activity: FragmentActivity, visible: RecyclerView, loader: () -> MessageLoaderHelperFactory) {
        clear()
        val window = visible.windowToken ?: return
        if (!visible.isShown || !visible.hasWindowFocus() || visible.scrollState != RecyclerView.SCROLL_STATE_IDLE) return
        val bounds = Rect()
        val rows = (0 until visible.childCount).asSequence().map { visible.getChildAt(it) }
            .filter { it.isShown && it.getLocalVisibleRect(bounds) }.sortedBy { it.top }
            .mapNotNull { row(visible, it) }
            .filter { !it.isInOutbox && !it.hasAttachments && !it.isMessageEncrypted && it.threadCount <= 1 &&
                it.folderId != it.account.draftsFolderId && !it.account.isOpenPgpProviderConfigured() }
            .distinctBy { it.messageReference }.take(2).toList()
        if (rows.isEmpty()) return
        list = visible
        visible.addOnScrollListener(movement)
        visible.addOnItemTouchListener(touch)
        visible.addOnAttachStateChangeListener(attached)
        val colors = activity.nativeReaderPalette()
        val dark = activity.nativeThemeIsDark()
        val quote = "--${activity.packageName.replace('.', '-')}__blockquote-default-border-color"
        val choices = ViewModelProvider(activity)[ReaderColorChoices::class.java]
        val generation = ReaderHtmlCache.shared.currentGeneration()
        val factory = loader()
        job = activity.lifecycleScope.launch {
            val lease = coroutineContext.job
            for (item in rows) {
                val ref = item.messageReference
                val original = choices.usesOriginal(ref)
                val candidate = withContext(Dispatchers.IO) {
                    try {
                        val result = factory.idleInboxHtml(ref, item.databaseId, item.account, generation) { lease.isActive }
                            ?: return@withContext null
                        if (!lease.isActive) return@withContext null
                        val projection = NativeReaderProjection(result.source, colors, dark, quote, original)
                        if (projection.layoutSource().length > 48 * 1024) return@withContext null
                        InboxReaderTheme(ref, item.account, item.databaseId, result.stamp, generation, window, projection)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    } catch (_: LinkageError) {
                        null
                    }
                }
                if (list !== visible || visible.windowToken !== window || !lease.isActive ||
                    generation != ReaderHtmlCache.shared.currentGeneration()) return@launch
                val stillDisplayed = (0 until visible.childCount).any {
                    val child = visible.getChildAt(it)
                    val bound = row(visible, child)
                    child.isShown && child.getLocalVisibleRect(bounds) && bound?.messageReference == ref &&
                        bound.databaseId == item.databaseId && bound.account === item.account
                }
                if (candidate != null && stillDisplayed) {
                    ready[ref] = candidate
                    ReaderOpenQaTrace.markContext("inbox-theme-ready")
                }
            }
        }
    }

    private fun cancelExcept(selected: MessageReference?) {
        job?.cancel()
        job = null
        if (selected == null) ready.clear() else ready.keys.retainAll(setOf(selected))
    }

    // A current authored row already has both products of the optional press: sanitized HTML and its theme.
    fun coversPress(reference: MessageReference, item: MessageListItem, visible: RecyclerView?): Boolean =
        visible != null && visible === list && ready[reference]?.coversPress(item, visible.windowToken) == true

    fun take(reference: MessageReference): InboxReaderTheme? = ready[reference].also { clear() }

    fun clear() {
        cancelExcept(null)
        list?.removeOnScrollListener(movement)
        list?.removeOnItemTouchListener(touch)
        list?.removeOnAttachStateChangeListener(attached)
        list = null
    }
}
