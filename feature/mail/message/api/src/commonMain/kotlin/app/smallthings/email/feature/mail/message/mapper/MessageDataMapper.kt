package app.smallthings.email.feature.mail.message.mapper

import app.smallthings.email.core.architecture.data.AsyncDataMapper
import app.smallthings.email.feature.mail.message.Message

interface MessageDataMapper<TDto> : AsyncDataMapper<Message, TDto>
