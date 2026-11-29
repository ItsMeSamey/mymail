package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.core.android.account.LegacyAccount
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.core.android.common.view.ReaderHandlerQaTiming
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory.PreparedReaderImagePolicy
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.legacy.view.MessageWebView
import app.smallthings.email.legacy.view.WebViewConfigProvider

/** Main-thread lease. A list press can transfer it once to the exact selected page. */
internal class PressedReaderDocument(
    private val pool: ReaderWebViewPool,
    private val row: MessageListItem,
    private val generation: Long,
) : AutoCloseable {
    val reference = row.messageReference
    private val poolEpoch = pool.pressEpoch
    private var renderer: MessageWebView? = null
    private var policy: PreparedReaderImagePolicy? = null
    private var closed = false
    private var earlyBody: MessageContainerView? = null
    private var listWidth = 0
    private var onEarlyRetired: (() -> Unit)? = null
    val hasLease: Boolean get() = renderer != null

    fun stateBeforeAdoptionForQa(): ReaderHandlerQaTiming.PressState {
        val view = renderer ?: return ReaderHandlerQaTiming.PressState.NO_LEASE
        if (!view.hasSubmittedPressedPlain) return ReaderHandlerQaTiming.PressState.ADOPTED_UNCONFIRMED
        return if (view.pendingPressedCommit) ReaderHandlerQaTiming.PressState.ADOPTED_PENDING
        else ReaderHandlerQaTiming.PressState.ADOPTED_COMMITTED
    }

    fun stage(host: FrameLayout, width: Int, height: Int, html: String, source: PreparedReaderImagePolicy,
              config: WebViewConfigProvider) {
        if (closed || renderer != null || pool.pressEpoch != poolEpoch || !host.isAttachedToWindow || width <= 0 || height <= 0 ||
            source.reference != reference || source.databaseId != row.databaseId || source.generation != generation ||
            source.hasExternalImages || ReaderHtmlCache.shared.currentGeneration() != generation) return
        val view = pool.acquireReady(host.context) ?: return
        renderer = view
        pool.pressedDocument = this
        policy = source
        try {
            view.configure(config.createForMessageView())
            view.setReaderNetworkAllowed(false)
            view.isFocusable = false
            view.isLongClickable = false
            view.isSaveEnabled = false
            view.visibility = View.INVISIBLE
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            host.addView(view, FrameLayout.LayoutParams(width, height))
            view.displayPressedPlainDocument(html)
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
        if (ReaderWebViewPool.from(destination) !== pool || window == null || view.windowToken !== window ||
            closed || earlyBody != null || pool.pressedDocument !== this || pool.pressEpoch != poolEpoch ||
            !view.hasSubmittedPressedPlain || !view.isAttachedToWindow || !view.isLaidOut || view.isLayoutRequested ||
            view.width <= 0 || !sameRoute(message) || message.databaseId != row.databaseId ||
            message.messagePartId != source.messagePartId || !message.isMimeType("text/plain") ||
            !message.isSet(Flag.X_DOWNLOADED_FULL) || message.hasAttachments() ||
            message.isSet(Flag.DELETED) || source.hasExternalImages || account !== row.account || currentAccount(source) !== account ||
            ReaderHtmlCache.shared.currentGeneration() != generation) return false

        val previous = view.parent as? ViewGroup ?: return false
        val body = build(view.pendingPressedCommit)
        listWidth = view.width
        earlyBody = body
        onEarlyRetired = { retired(body) }
        return try {
            previous.removeView(view)
            body.addView(view, 0, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            view.observePressedParentLayout(body, laidOut)
            true
        } catch (_: RuntimeException) {
            close()
            false
        }
    }

    private fun sameRoute(message: LocalMessage) = message.accountId == reference.accountId &&
        message.folder.databaseId == reference.folderId && message.uid == reference.uid

    fun takeSelected(
        target: ReaderWebViewPool,
        context: Context,
        info: MessageViewInfo,
        currentAccount: (PreparedReaderImagePolicy) -> LegacyAccount?,
        selected: () -> Boolean,
        usesReaderHtml: () -> Boolean,
    ): MessageWebView? = takeSelected(target, context, info, currentAccount, selected, usesReaderHtml, null)

    fun takeSelected(
        target: ReaderWebViewPool,
        context: Context,
        info: MessageViewInfo,
        currentAccount: (PreparedReaderImagePolicy) -> LegacyAccount?,
        selected: () -> Boolean,
        usesReaderHtml: () -> Boolean,
        finalParent: MessageContainerView?,
    ): MessageWebView? {
        val source = policy ?: return null
        val message = info.message as? LocalMessage ?: return null
        if (target !== pool || ReaderWebViewPool.from(context) !== pool || pool.pressedDocument !== this ||
            pool.pressEpoch != poolEpoch || !selected() || !sameRoute(message)) return null

        // The exact selected route can reuse its renderer for a fresh navigation even when the
        // prepared document is no longer authoritative. Promotion has stricter admission.
        fun canKeepDocument() = pool.pressEpoch == poolEpoch && selected() && sameRoute(message) &&
            usesReaderHtml() && currentAccount(source) === row.account && info.rootPart === message &&
            message.isMimeType("text/plain") && !info.isMessageIncomplete && info.cryptoResultAnnotation == null &&
            info.extraText == null && info.attachments.isNullOrEmpty() && info.extraAttachments.isNullOrEmpty() &&
            !info.hasExternalImages && message.databaseId == row.databaseId && message.messagePartId == source.messagePartId &&
            ReaderHtmlCache.shared.currentGeneration() == generation

        val body = earlyBody
        val earlyView = renderer
        if (body != null && body === finalParent && earlyView != null && earlyView.parent === body && body.context === context) {
            val adopted = pool.adoptPressed(context, earlyView, listWidth, ::canKeepDocument, body) ?: return null
            closed = true
            pool.pressedDocument = null
            renderer = null
            earlyBody = null
            onEarlyRetired = null
            adopted.isFocusable = true
            return adopted
        }
        val stagedWidth = renderer?.takeIf { it.isAttachedToWindow && it.isLaidOut && !it.isLayoutRequested }?.width ?: 0
        val view = detach() ?: return null
        val adopted = pool.adoptReady(context, view, stagedWidth, ::canKeepDocument)
        if (adopted == null) pool.release(view)
        return adopted
    }

    private fun detach(): MessageWebView? {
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
