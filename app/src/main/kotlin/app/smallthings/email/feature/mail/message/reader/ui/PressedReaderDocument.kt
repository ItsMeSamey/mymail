package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.core.android.account.LegacyAccount
import android.content.Context
import android.content.res.Configuration
import android.os.IBinder
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.legacy.view.NativeReaderProjection
import app.smallthings.email.core.android.webkit.WebViewConfig
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory.PreparedReaderImagePolicy
import app.smallthings.email.legacy.mailstore.LocalFolder.ReaderBodyStamp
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
            configuration == root.resources.configuration && config == settings.createForMessageView()
    }

    suspend fun stageAuthored(host: FrameLayout, html: String, source: PreparedReaderImagePolicy,
                              config: WebViewConfigProvider, original: Boolean,
                              resolve: suspend (NativeReaderProjection) -> Boolean, eligible: () -> Boolean,
                              body: AuthoredBody = AuthoredBody.Html) {
        if (closed || !pool.hasReady || !eligible() || pool.pressEpoch != poolEpoch || !host.isAttachedToWindow ||
            html.length > 16384 || source.reference != reference || source.databaseId != row.databaseId ||
            source.generation != generation) return
        val window = PressWindow(host.rootView, config, config.createForMessageView())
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
