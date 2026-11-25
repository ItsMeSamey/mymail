package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.helper.SizeFormatter
import app.smallthings.email.feature.mail.message.reader.api.R as MessageReaderR
import android.app.Dialog
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ImageView
import androidx.core.content.ContextCompat
import kotlinx.collections.immutable.ImmutableList
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.mail.message.reader.api.ui.component.organism.acceptsReaderSheetAction
import app.smallthings.email.feature.mail.message.reader.api.ui.component.organism.showReaderSheet
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeSettingsRowStyle

internal data class AttachmentListItemModel(
    val attachment: AttachmentViewInfo,
    val isLocked: Boolean,
)

/** Reverb attachment actions; data, decryption, open and save ownership remain in the reader. */
internal fun AttachmentListModalBottomSheet(
    anchor: View,
    attachments: ImmutableList<AttachmentListItemModel>,
    sizeFormatter: SizeFormatter,
    onDismissRequest: () -> Unit,
    onAttachmentClick: (AttachmentViewInfo) -> Unit,
    onSaveClick: (AttachmentViewInfo) -> Unit,
    onSaveAllClick: () -> Unit,
): Dialog {
    var dialog: Dialog? = null
    val context = anchor.context
    val ui = context.reverbUiEnvironment()
    val groupRecipe = ui.appearance.groupSurfaces.settingsGroup
    val body = groupRecipe.create(context).apply { groupRecipe.bind(this, ui.colors) }
    val rows = mutableListOf<NativeSettingsRow>()
    val buttons = mutableListOf<Pair<NativeMaterialButtonView, String>>()
    fun iconAction(icon: Int, description: String, action: () -> Unit): NativeMaterialButtonView =
        NativeMaterialButtonView(
            context, ui.appearance.buttons.raisedIcon, ui.textDensity, ui.fontResolver, onClick = action,
        ).apply {
            contentDescription = description
            setLeadingView(ImageView(context).apply { setImageDrawable(ContextCompat.getDrawable(context, icon)) })
            bind("", true, ui.colors.buttonPalette)
            buttons += this to ""
        }
    attachments.forEach { item ->
        val attachment = item.attachment
        val canAct = attachment.hasReaderActions
        val displayName = attachment.displayName
        val title = when {
            displayName == null -> context.getString(MessageReaderR.string.unnamed_attachment_title)
            item.isLocked && canAct -> context.getString(MessageReaderR.string.encrypted_attachment_title)
            else -> displayName
        }
        val size = attachment.size.takeUnless { it == AttachmentViewInfo.UNKNOWN_SIZE }?.let(sizeFormatter::formatSize)
        val detail = when {
            !canAct -> context.getString(MessageReaderR.string.reader_attachment_unavailable)
            item.isLocked -> context.getString(R.string.locked_attach_unencrypted)
            else -> size
        }
        val row = NativeSettingsRow(
            context, ui.colors.settingsControls, NativeSettingsRowStyle(containerFill = true),
        ).apply {
            bind(
                title = title,
                detail = detail,
                icon = ContextCompat.getDrawable(context, if (item.isLocked) Icons.Outlined.Lock else Icons.Outlined.Description),
                value = size.takeUnless { canAct },
                onClick = if (canAct) {
                    { if (dialog?.acceptsReaderSheetAction() == true) onAttachmentClick(attachment) }
                } else {
                    null
                },
            )
            if (canAct) {
                val accessoryButtons = mutableListOf<NativeMaterialButtonView>()
                val actions = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    if (item.isLocked) {
                        val unlock = iconAction(
                            R.drawable.ic_attachment_visibility,
                            context.getString(R.string.locked_attach_unlock),
                        ) { onAttachmentClick(attachment) }
                        accessoryButtons += unlock
                        addView(NativeButtonTouchTarget(unlock))
                    }
                    val save = iconAction(
                        Icons.Outlined.Download,
                        context.getString(R.string.save_attachment_action),
                    ) { onSaveClick(attachment) }
                    accessoryButtons += save
                    addView(NativeButtonTouchTarget(save))
                }
                setAccessory(actions) { ink -> accessoryButtons.forEach { it.setLeadingImageTint(ink) } }
            }
        }
        rows += row
        body.addRow(row, NativeGroupLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
    }
    val footer = if (attachments.any { !it.isLocked && it.attachment.canSaveToReaderDirectory }) {
        val saveAllLabel = context.getString(R.string.message_view_attachments_save_all)
        val saveAll = NativeMaterialButtonView(
            context, ui.appearance.buttons.neutralText, ui.textDensity, ui.fontResolver, onClick = onSaveAllClick,
        ).apply {
            setLeadingIcon(ContextCompat.getDrawable(context, Icons.Outlined.Download))
            bind(saveAllLabel, true, ui.colors.buttonPalette)
            buttons += this to saveAllLabel
        }
        LinearLayout(context).apply {
            gravity = Gravity.END
            addView(NativeButtonTouchTarget(saveAll))
        }
    } else {
        null
    }
    return showReaderSheet(
        anchor = anchor,
        content = body,
        title = context.getString(R.string.message_view_attachments_title),
        actions = footer,
        onDismiss = onDismissRequest,
        onPaletteChange = { current ->
            groupRecipe.bind(body, current.colors)
            rows.forEach { it.applyPalette(current.colors.settingsControls) }
            buttons.forEach { (button, label) ->
                button.bindTypography(current.textDensity, current.fontResolver)
                button.bind(label, true, current.colors.buttonPalette)
            }
        },
        onDispose = { buttons.forEach { (button, _) -> button.close() } },
    ).also { dialog = it }
}
