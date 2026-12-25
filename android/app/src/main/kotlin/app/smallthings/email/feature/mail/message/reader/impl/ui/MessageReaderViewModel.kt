package app.smallthings.email.feature.mail.message.reader.impl.ui

import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import app.smallthings.email.feature.mail.message.reader.api.ui.attachment.AttachmentUiItem
import app.smallthings.email.feature.mail.message.reader.api.domain.MessageReaderAction
import app.smallthings.email.feature.mail.message.reader.api.domain.mapper.AttachmentViewInfoMapper
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract
import app.smallthings.email.legacy.mail.Part

class MessageReaderViewModel(
    private val attachmentViewInfoMapper: AttachmentViewInfoMapper<Part>,
    initialState: MessageReaderViewContract.State<Part> = MessageReaderViewContract.State(),
) : MessageReaderViewContract.ViewModel<Part>(state = initialState) {
    override fun event(event: MessageReaderViewContract.Event<Part>) {
        when (event) {
            is MessageReaderViewContract.Event.UpdateAttachments -> updateAttachments(event)
            is MessageReaderViewContract.Event.RefreshAttachment -> refreshAttachment(event)

            is MessageReaderViewContract.Event.CloseMessageReaderBottomSheet<*> -> updateState {
                it.copy(showReaderActionsBottomSheet = false)
            }

            is MessageReaderViewContract.Event.OnMessageReaderBottomSheetActionClick<*> ->
                handleOnMessageReaderBottomSheetActionClick(event.action)

            is MessageReaderViewContract.Event.OpenMessageReaderBottomSheet<*> -> updateState {
                it.copy(showReaderActionsBottomSheet = true)
            }
        }
    }

    private fun handleOnMessageReaderBottomSheetActionClick(action: MessageReaderAction) {
        updateState { state ->
            state.copy(showReaderActionsBottomSheet = false)
        }

        when (action) {
            MessageReaderAction.Reply -> emitEffect(MessageReaderViewContract.Effect.TriggerOnReplyListener)
            MessageReaderAction.ReplyAll -> emitEffect(MessageReaderViewContract.Effect.TriggerOnReplyAllListener)
        }
    }

    private fun refreshAttachment(event: MessageReaderViewContract.Event.RefreshAttachment<Part>) {
        val attachment = event.attachment
        if (!attachment.isContentAvailable) return
        updateState { state ->
            val index = state.attachments.indexOfFirst {
                it.id.uri == attachment.uri && it.part === attachment.getPart()
            }
            if (index < 0) return@updateState state
            val refreshed = with(attachmentViewInfoMapper) {
                attachment.toUiItem(encrypted = state.attachments[index].encrypted)
            }
            state.copy(attachments = state.attachments.toPersistentList().set(index, refreshed))
        }
    }

    private fun updateAttachments(event: MessageReaderViewContract.Event.UpdateAttachments<Part>) {
        val rows = persistentListOf<AttachmentUiItem<Part>>().builder()
        val ordinary = event.nonInlineAttachments
        val extra = event.extraNonInlineAttachments
        // Preserve the lock on an original also present in the extra group.
        val locked = if (ordinary.size <= 1 || extra.size <= 1) extra else extra.toHashSet()
        with(attachmentViewInfoMapper) {
            for (part in ordinary) if (!part.isInlineAttachment()) rows.add(part.toUiItem(encrypted = part in locked))
            for (part in extra) if (!part.isInlineAttachment()) rows.add(part.toUiItem(encrypted = true))
        }
        val next = rows.build()
        updateState { it.copy(attachments = next) }
    }
}
