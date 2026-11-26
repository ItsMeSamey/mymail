package app.smallthings.email.legacy.ui.messageview

import android.annotation.SuppressLint
import android.view.Menu
import android.view.View
import androidx.annotation.DrawableRes
import androidx.appcompat.view.menu.MenuBuilder
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction
import app.smallthings.email.legacy.ui.R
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

    fun show() = popup.show()

    override fun close() = popup.close()

    companion object {
        @JvmStatic
        fun messageActions(anchor: View, additional: List<ReplyAction>, action: Action): NativeReaderMenu {
            return NativeReaderMenu(anchor, messageEntries(anchor, additional), action)
        }

        internal fun messageEntries(anchor: View, additional: List<ReplyAction>): List<Entry> {
            val context = anchor.context
            return buildList {
                if (ReplyAction.REPLY in additional) {
                    add(Entry(R.id.reply, context.getString(R.string.reply_action), Icons.Outlined.Reply))
                }
                if (ReplyAction.REPLY_ALL in additional) {
                    add(Entry(R.id.reply_all, context.getString(R.string.reply_all_action), Icons.Outlined.ReplyAll))
                }
                add(Entry(R.id.forward, context.getString(R.string.forward_action), Icons.Outlined.Forward))
                add(Entry(
                    R.id.forward_as_attachment,
                    context.getString(R.string.forward_as_attachment_action),
                    Icons.Outlined.Attachment,
                ))
                add(Entry(
                    R.id.edit_as_new_message,
                    context.getString(R.string.edit_as_new_message_action),
                    Icons.Outlined.Edit,
                ))
                add(Entry(R.id.share, context.getString(R.string.send_alternate_action), R.drawable.ic_share))
            }
        }
    }
}
