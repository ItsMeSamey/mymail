package app.smallthings.email.legacy.ui.messageview

import android.annotation.SuppressLint
import android.content.Context
import android.view.Menu
import android.view.View
import androidx.annotation.DrawableRes
import androidx.appcompat.view.menu.MenuBuilder
import app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction
import app.smallthings.email.feature.mail.message.reader.ui.NativeMessageCapability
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
        private val ids = intArrayOf(R.id.reply, R.id.reply_all, R.id.forward, R.id.forward_as_attachment)
        private val labels = intArrayOf(R.string.reply_action, R.string.reply_all_action,
            R.string.forward_action, R.string.forward_as_attachment_action)
        private val icons = intArrayOf(R.drawable.ic_reply, R.drawable.ic_reply_all, R.drawable.ic_forward, R.drawable.ic_attachment)

        internal fun plan(anchorId: Int, replies: () -> List<ReplyAction>): Int = when (anchorId) {
            R.id.reader_header_reply -> replies().let {
                NativeMessageCapability.headerPlan(1, ReplyAction.REPLY in it, ReplyAction.REPLY_ALL in it)
            }
            R.id.reader_header_forward -> NativeMessageCapability.headerPlan(2, false, false)
            else -> 0
        }

        internal fun admits(plan: Int, id: Int): Boolean =
            ids.indexOf(id).let { it >= 0 && (plan and (1 shl it) != 0) }

        internal fun entries(context: Context, plan: Int): List<Entry> = buildList {
            for (slot in ids.indices) if (plan and (1 shl slot) != 0) {
                add(Entry(ids[slot], context.getString(labels[slot]), icons[slot]))
            }
        }

        internal fun choose(anchor: View, context: Context, plan: Int, onAction: Action): NativeReaderMenu? {
            if (plan and 16 != 0) return NativeReaderMenu(anchor, entries(context, plan), onAction)
            if (plan != 0) onAction.onAction(ids[plan.countTrailingZeroBits()])
            return null
        }

        internal fun overflowEntries(context: Context): List<Entry> = listOf(
            Entry(R.id.edit_as_new_message, context.getString(R.string.edit_as_new_message_action), R.drawable.ic_edit),
            Entry(R.id.share, context.getString(R.string.send_alternate_action), R.drawable.ic_share),
        )
    }
}
