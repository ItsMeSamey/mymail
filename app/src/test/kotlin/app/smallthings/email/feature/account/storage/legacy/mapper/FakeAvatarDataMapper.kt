package app.smallthings.email.feature.account.storage.legacy.mapper

import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.storage.mapper.AvatarDataMapper
import app.smallthings.email.feature.account.storage.profile.AvatarDto

class FakeAvatarDataMapper(
    private val dto: AvatarDto,
    private val domain: Avatar,
) : AvatarDataMapper {
    override fun toDomain(dto: AvatarDto): Avatar = domain

    override fun toDto(domain: Avatar): AvatarDto = dto
}
