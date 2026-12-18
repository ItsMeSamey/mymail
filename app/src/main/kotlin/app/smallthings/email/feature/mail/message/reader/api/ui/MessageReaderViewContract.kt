package app.smallthings.email.feature.mail.message.reader.api.ui

import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.feature.mail.message.reader.api.domain.MessageReaderAction
import app.smallthings.email.feature.mail.message.reader.api.domain.mapper.AttachmentViewInfoMapper
import app.smallthings.email.feature.mail.message.reader.api.ui.attachment.AttachmentUiItem

interface MessageReaderViewContract {
    abstract class ViewModel<TPart>(state: State<TPart>) :
        BaseViewModel<State<TPart>, Event<TPart>, Effect>(initialState = state)

    data class State<TPart>(
        val showReaderActionsBottomSheet: Boolean = false,
        val messageReaderActions: ImmutableSet<MessageReaderAction> =
            persistentSetOf(MessageReaderAction.Reply, MessageReaderAction.ReplyAll),
        val attachments: ImmutableList<AttachmentUiItem<TPart>> = persistentListOf(),
    )

    sealed interface Event<TPart> {
        data class UpdateAttachments<TPart>(
            val nonInlineAttachments: List<AttachmentViewInfoMapper.AttachmentMetadata<TPart>>,
            val extraNonInlineAttachments: List<AttachmentViewInfoMapper.AttachmentMetadata<TPart>>,
        ) : Event<TPart>

        /**
         * Refresh a completed attachment from the currently displayed message. The caller admits
         * its current metadata instance before dispatch; URI/part matching alone cannot identify
         * a rendering generation, particularly when the nullable part is absent.
         */
        data class RefreshAttachment<TPart>(
            val attachment: AttachmentViewInfoMapper.AttachmentMetadata<TPart>,
        ) : Event<TPart>

        class OpenMessageReaderBottomSheet<TPart> : Event<TPart>
        class CloseMessageReaderBottomSheet<TPart> : Event<TPart>

        data class OnMessageReaderBottomSheetActionClick<TPart>(val action: MessageReaderAction) : Event<TPart>
    }

    sealed interface Effect {
        data object TriggerOnReplyListener : Effect
        data object TriggerOnReplyAllListener : Effect
    }
}
