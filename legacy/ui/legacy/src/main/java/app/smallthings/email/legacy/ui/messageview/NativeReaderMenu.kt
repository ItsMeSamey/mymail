package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.view.Choreographer
import android.view.View
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction
import app.smallthings.email.legacy.ui.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import smallthingz.ui.components.NativeMenuChoices
import smallthingz.ui.components.NativeMenuColors
import smallthingz.ui.components.NativeMenuIcons
import smallthingz.ui.components.NativePopupMenu
import smallthingz.ui.platform.AndroidUiFrameClock
import smallthingz.ui.scroll.NativeVerticalScrollState

/** One transient native popup. The caller owns stable IDs, labels and admitted actions. */
class NativeReaderMenu(
    private val anchor: View,
    private val entries: List<Entry>,
    private val onAction: Action,
) : AutoCloseable {
    data class Entry(val id: Int, val label: String)
    fun interface Action { fun onAction(id: Int) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var popup: NativePopupMenu<Unit>? = null
    private var closed = false
    private var dismissing = false
    private val attachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = close()
    }

    fun show() {
        if (closed || popup != null) return
        if (!anchor.isAttachedToWindow || entries.isEmpty()) {
            close()
            return
        }
        val ui = anchor.context.reverbUiEnvironment()
        val colors = NativeMenuColors(
            ui.colors.raised, ui.colors.surfaceContainerHigh, ui.colors.ink,
            ui.colors.muted, ui.colors.primary,
        )
        val menu = NativePopupMenu(
            anchor, ui.textDensity, ui.appearance.typography.buttonLabelStyle, ui.fontResolver,
            colors, NativeVerticalScrollState(), AndroidUiFrameClock(Choreographer.getInstance()),
            scope, object : NativeMenuIcons<Unit> {
                override val check = Unit
                override fun create(context: Context, icon: Unit, color: Int) = View(context)
                override fun bind(view: View, icon: Unit, color: Int) = Unit
            }, ui.appearance.modals.anchoredPanel,
            onDismissRequest = {
                if (!closed && !dismissing) {
                    dismissing = true
                    popup?.expanded(false)
                }
            },
            onTerminal = { close() },
        )
        popup = menu
        // The source action menus are text-only, with no selected/checkable option.
        menu.bindChoices(
            NativeMenuChoices<Int?>(null, entries.map { it.id }) { id ->
                entries.first { it.id == id }.label
            }, colors,
        ) { id ->
            if (!closed && !dismissing && id != null) {
                close()
                onAction.onAction(id)
            }
        }
        anchor.addOnAttachStateChangeListener(attachment)
        try {
            menu.show()
        } catch (failure: Throwable) {
            try { close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        anchor.removeOnAttachStateChangeListener(attachment)
        val current = popup
        popup = null
        try { current?.close() } finally { scope.cancel() }
    }

    companion object {
        @JvmStatic
        fun messageActions(anchor: View, additional: List<ReplyAction>, action: Action): NativeReaderMenu {
            val entries = buildList {
                if (ReplyAction.REPLY in additional) add(Entry(R.id.reply, anchor.context.getString(R.string.reply_action)))
                if (ReplyAction.REPLY_ALL in additional) {
                    add(Entry(R.id.reply_all, anchor.context.getString(R.string.reply_all_action)))
                }
                add(Entry(R.id.forward, anchor.context.getString(R.string.forward_action)))
                add(Entry(R.id.forward_as_attachment, anchor.context.getString(R.string.forward_as_attachment_action)))
                add(Entry(R.id.edit_as_new_message, anchor.context.getString(R.string.edit_as_new_message_action)))
                add(Entry(R.id.share, anchor.context.getString(R.string.send_alternate_action)))
            }
            return NativeReaderMenu(anchor, entries, action)
        }
    }
}
