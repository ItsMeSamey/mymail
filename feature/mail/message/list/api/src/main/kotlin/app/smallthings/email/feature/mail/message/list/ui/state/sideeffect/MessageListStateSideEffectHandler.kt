package app.smallthings.email.feature.mail.message.list.ui.state.sideeffect

import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.common.state.sideeffect.StateSideEffectHandler
import app.smallthings.email.feature.mail.message.list.ui.effect.MessageListEffect
import app.smallthings.email.feature.mail.message.list.ui.event.MessageListEvent
import app.smallthings.email.feature.mail.message.list.ui.state.MessageListState

abstract class MessageListStateSideEffectHandler(
    logger: Logger,
    dispatch: suspend (MessageListEvent) -> Unit,
    dispatchUiEffect: suspend (MessageListEffect) -> Unit = {},
) : StateSideEffectHandler<MessageListState, MessageListEvent, MessageListEffect>(logger, dispatch, dispatchUiEffect)

interface MessageListStateSideEffectHandlerFactory :
    StateSideEffectHandler.Factory<MessageListState, MessageListEvent, MessageListEffect>
