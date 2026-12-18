package app.smallthings.email.feature.mail.message.reader.impl.ui.molecule

import android.app.Dialog
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.R as AppCompatR
import kotlinx.collections.immutable.ImmutableSet
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.feature.mail.message.reader.api.domain.MessageReaderAction
import app.smallthings.email.feature.mail.message.reader.api.ui.bridge.MessageReaderBottomSheet
import app.smallthings.email.feature.mail.message.reader.api.ui.component.organism.showReaderSheet
import org.smallthingz.ui.SettingsActionRow

object DefaultMessageReaderBottomSheet : MessageReaderBottomSheet {
    override fun show(anchor: View, actions: ImmutableSet<MessageReaderAction>,
        onClick: (MessageReaderAction) -> Unit, onDismiss: () -> Unit): Dialog {
        var dialog: Dialog? = null
        return showReaderSheet(anchor, onDismiss) { canActivate ->
            val rows = LinearLayout(anchor.context).apply { orientation = LinearLayout.VERTICAL }
            actions.forEachIndexed { index, action ->
                val (label, icon) = when (action) {
                    MessageReaderAction.Reply -> R.string.reader_action_reply to R.drawable.ic_reply
                    MessageReaderAction.ReplyAll -> R.string.reader_action_reply_all to R.drawable.ic_reply_all
                }
                val row = SettingsActionRow(anchor.context, AppCompatR.attr.isLightTheme).apply {
                    bind(context.getString(label), null, context.getDrawable(icon)) {
                        if (canActivate()) {
                            onClick(action)
                            dialog?.dismiss()
                        }
                    }
                    setEdges(index == 0, index == actions.size - 1)
                }
                rows.addView(row, LinearLayout.LayoutParams(-1, -2))
            }
            SheetContentSlots(rows)
        }.also { dialog = it }
    }
}
