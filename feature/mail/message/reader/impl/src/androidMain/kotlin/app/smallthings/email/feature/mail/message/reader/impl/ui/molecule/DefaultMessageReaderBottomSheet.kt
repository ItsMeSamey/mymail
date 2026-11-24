package app.smallthings.email.feature.mail.message.reader.impl.ui.molecule

import android.app.Dialog
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import kotlinx.collections.immutable.ImmutableSet
import app.smallthings.email.feature.mail.message.reader.api.R
import app.smallthings.email.feature.mail.message.reader.api.domain.MessageReaderAction
import app.smallthings.email.feature.mail.message.reader.api.ui.bridge.MessageReaderBottomSheet
import app.smallthings.email.feature.mail.message.reader.api.ui.component.organism.readerControlPalette
import app.smallthings.email.feature.mail.message.reader.api.ui.component.organism.acceptsReaderSheetAction
import app.smallthings.email.feature.mail.message.reader.api.ui.component.organism.showReaderSheet
import smallthingz.ui.components.NativeSettingsRow

object DefaultMessageReaderBottomSheet : MessageReaderBottomSheet {
    override fun show(
        anchor: View,
        actions: ImmutableSet<MessageReaderAction>,
        onClick: (MessageReaderAction) -> Unit,
        onDismiss: () -> Unit,
    ): Dialog {
        val context = anchor.context
        val palette = readerControlPalette(context)
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        var dialog: Dialog? = null
        val rows = mutableListOf<NativeSettingsRow>()
        actions.forEach { action ->
            val row = NativeSettingsRow(context, palette).apply {
                val (label, icon) = when (action) {
                    MessageReaderAction.Reply -> R.string.reader_action_reply to R.drawable.reader_reply
                    MessageReaderAction.ReplyAll -> R.string.reader_action_reply_all to R.drawable.reader_reply_all
                }
                bind(
                    title = context.getString(label),
                    icon = ContextCompat.getDrawable(context, icon),
                    onClick = {
                        if (dialog?.acceptsReaderSheetAction() == true) {
                            onClick(action)
                            dialog?.dismiss()
                        }
                    },
                )
            }
            rows += row
            body.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
        return showReaderSheet(
            anchor, body, onDismiss,
            onPaletteChange = { current -> rows.forEach { it.applyPalette(current.colors.settingsControls) } },
        ).also { dialog = it }
    }
}
