package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.core.android.account.LegacyAccount
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory.PreparedReaderImagePolicy
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.WebViewConfigProvider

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
    val hasLease: Boolean get() = renderer != null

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
            val viewConfig = config.createForMessageView()
            if (originalColors) view.configure(viewConfig, true) else view.configure(viewConfig)
            view.isFocusable = false
            view.isLongClickable = false
            view.isSaveEnabled = false
            view.visibility = View.INVISIBLE
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            host.addView(view, FrameLayout.LayoutParams(width, height))
            view.displayPreview(html, pressedPlain = true) {}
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

    private fun sameRoute(message: LocalMessage) = message.accountId == reference.accountId &&
        message.folder.databaseId == reference.folderId && message.uid == reference.uid

    fun takeSelected(
        target: ReaderBodyPool,
        context: Context,
        info: MessageViewInfo,
        selected: () -> Boolean,
        finalParent: MessageContainerView? = null,
    ): NativeMessageBodyView? {
        val message = info.message as? LocalMessage ?: return null
        if (target !== pool || ReaderBodyPool.from(context) !== pool || pool.pressedDocument !== this ||
            pool.pressEpoch != poolEpoch || !selected() || !sameRoute(message)) return null

        val source = policy
        if (source == null || message.databaseId != source.databaseId || message.messagePartId != source.messagePartId ||
            !message.isMimeType("text/plain") || !message.isSet(Flag.X_DOWNLOADED_FULL) || message.isSet(Flag.DELETED) ||
            message.hasAttachments() || info.hasExternalImages || ReaderHtmlCache.shared.currentGeneration() != generation) {
            renderer?.discardPressedLayout()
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

    private fun detach(): NativeMessageBodyView? {
        if (closed) return null
        closed = true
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
