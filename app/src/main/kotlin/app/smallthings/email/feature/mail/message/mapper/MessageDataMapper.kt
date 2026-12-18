package app.smallthings.email.feature.mail.message.mapper

import app.smallthings.email.feature.mail.message.Message

/** Converts a received or locally stored message into its domain representation. */
interface MessageDataMapper<TDto> {
    suspend fun toDomain(dto: TDto): Message
}
