package app.smallthings.email.legacy.ui.messageview

import android.app.Dialog
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.R as AppCompatR
import app.smallthings.email.android.R
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.feature.mail.message.reader.api.ui.component.organism.showReaderSheet
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.ui.helper.SizeFormatter
import kotlinx.collections.immutable.ImmutableList
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeSettingsLabel
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.RaisedIconAction
import org.smallthingz.ui.SettingsActionRow

internal data class AttachmentListItemModel(
    val attachment: AttachmentViewInfo,
    val isLocked: Boolean,
)

/** Mail owns the attachments and their actions. The dialog admits input only while its window is active. */
internal fun AttachmentListModalBottomSheet(
    anchor: View,
    attachments: ImmutableList<AttachmentListItemModel>,
    sizeFormatter: SizeFormatter,
    onDismissRequest: () -> Unit,
    onAttachmentClick: (AttachmentViewInfo) -> Unit,
    onSaveClick: (AttachmentViewInfo) -> Unit,
    onSaveAllClick: () -> Unit,
): Dialog {
    val context = anchor.context
    val theme = AppCompatR.attr.isLightTheme
    var saveAll: MaterialActionButton? = null
    return showReaderSheet(anchor, onDismissRequest, context.getString(R.string.message_view_attachments_title),
        onDispose = { saveAll?.close() }) { canActivate ->
        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        attachments.forEachIndexed { index, item ->
            val attachment = item.attachment
            val canAct = attachment.hasReaderActions
            val name = when {
                attachment.displayName == null -> context.getString(R.string.unnamed_attachment_title)
                item.isLocked && canAct -> context.getString(R.string.encrypted_attachment_title)
                else -> requireNotNull(attachment.displayName)
            }
            val size = attachment.size.takeUnless { it == AttachmentViewInfo.UNKNOWN_SIZE }?.let(sizeFormatter::formatSize)
            val detail = when {
                !canAct -> context.getString(R.string.reader_attachment_unavailable)
                item.isLocked -> context.getString(R.string.locked_attach_unencrypted)
                else -> size
            }
            val row = SettingsActionRow(context, theme).apply {
                val icon = if (item.isLocked) Icons.Outlined.Lock else Icons.Outlined.Description
                bind(name, detail, context.getDrawable(icon), if (canAct) {
                    { if (canActivate()) onAttachmentClick(attachment) }
                } else null)
                setEdges(index == 0, index == attachments.lastIndex)
            }
            if (canAct) {
                val actions = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
                fun action(icon: Int, label: Int, activate: () -> Unit) {
                    val button = RaisedIconAction(context, requireNotNull(context.getDrawable(icon)), context.getString(label), theme)
                    button.bindAction(true) { if (canActivate()) activate() }
                    actions.addView(button, LinearLayout.LayoutParams(-2, -2))
                }
                if (item.isLocked) action(R.drawable.ic_attachment_visibility, R.string.locked_attach_unlock) { onAttachmentClick(attachment) }
                action(Icons.Outlined.Download, R.string.save_attachment_action) { onSaveClick(attachment) }
                row.setAccessory(actions, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END))
            } else if (size != null) {
                val value = NativeSettingsLabel(context, NativeSettingsLabel.Role.ACTION_DETAIL, theme).apply { setLabel(size) }
                row.setAccessory(value, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END))
            }
            rows.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        val label = context.getString(R.string.message_view_attachments_save_all)
        val footer = if (attachments.any { !it.isLocked && it.attachment.canSaveToReaderDirectory }) {
            val button = MaterialActionButton(context, MaterialActionButton.Role.NEUTRAL_TEXT, {
                if (canActivate()) onSaveAllClick()
            }).apply {
                setLeadingIcon(context.getDrawable(Icons.Outlined.Download))
            }
            saveAll = button
            LinearLayout(context).apply { gravity = Gravity.END; addView(button, LinearLayout.LayoutParams(-2, -2)) }
        } else null
        SheetContentSlots(rows, footer) {
            saveAll?.bind(label, true, NativeSurfaceMaterial.isDark(context, theme))
        }
    }
}
