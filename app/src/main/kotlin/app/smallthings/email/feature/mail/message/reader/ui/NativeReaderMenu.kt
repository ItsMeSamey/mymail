package app.smallthings.email.legacy.ui.messageview

import android.annotation.SuppressLint
import android.content.Context
import android.view.Menu
import android.view.View
import androidx.annotation.DrawableRes
import androidx.appcompat.view.menu.MenuBuilder
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailMenu

/** Reader and participant commands use the same native popup as the toolbar overflow. */
@SuppressLint("RestrictedApi") // Creates the existing AppCompat Menu model without a second popup.
class NativeReaderMenu(
    anchor: View,
    entries: List<Entry>,
    onAction: Action,
) : AutoCloseable {
    data class Entry(val id: Int, val label: String, @DrawableRes val icon: Int)
    fun interface Action { fun onAction(id: Int) }

    private val menu = MenuBuilder(anchor.context).apply {
        entries.forEachIndexed { index, entry ->
            add(Menu.NONE, entry.id, index, entry.label).apply {
                setIcon(entry.icon)
                setOnMenuItemClickListener { item ->
                    onAction.onAction(item.itemId)
                    true
                }
            }
        }
    }
    private val popup = NativeMailMenu(anchor, menu)

    internal val isShowing get() = popup.isShowing

    fun show() = popup.show()

    override fun close() = popup.close()

    companion object {
        internal fun choose(anchor: View, entries: List<Entry>, onAction: Action): NativeReaderMenu? {
            if (entries.isEmpty()) return null
            if (entries.size == 1) {
                onAction.onAction(entries.single().id)
                return null
            }
            return NativeReaderMenu(anchor, entries, onAction)
        }


        internal fun replyEntries(context: Context, actions: List<ReplyAction>): List<Entry> = buildList {
            if (ReplyAction.REPLY in actions) {
                add(Entry(R.id.reply, context.getString(R.string.reply_action), Icons.Outlined.Reply))
            }
            if (ReplyAction.REPLY_ALL in actions) {
                add(Entry(R.id.reply_all, context.getString(R.string.reply_all_action), Icons.Outlined.ReplyAll))
            }
        }

        internal fun forwardEntries(context: Context): List<Entry> = listOf(
            Entry(R.id.forward, context.getString(R.string.forward_action), Icons.Outlined.Forward),
            Entry(
                R.id.forward_as_attachment,
                context.getString(R.string.forward_as_attachment_action),
                Icons.Outlined.Attachment,
            ),
        )

        internal fun overflowEntries(context: Context): List<Entry> = listOf(
            Entry(R.id.edit_as_new_message, context.getString(R.string.edit_as_new_message_action), Icons.Outlined.Edit),
            Entry(R.id.share, context.getString(R.string.send_alternate_action), R.drawable.ic_share),
        )
    }
}
