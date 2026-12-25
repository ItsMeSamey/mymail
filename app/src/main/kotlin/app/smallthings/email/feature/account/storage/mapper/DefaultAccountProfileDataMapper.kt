package app.smallthings.email.feature.account.storage.mapper

import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.profile.AccountProfile
import app.smallthings.email.feature.account.storage.mapper.AccountProfileDataMapper
import app.smallthings.email.feature.account.storage.mapper.AvatarDataMapper
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto

class DefaultAccountProfileDataMapper(
    private val avatarMapper: AvatarDataMapper,
) : AccountProfileDataMapper {
    override fun toDomain(dto: ProfileDto): AccountProfile {
        return AccountProfile(
            id = dto.id,
            name = dto.name,
            color = dto.color,
            avatar = avatarMapper.toDomain(dto.avatar),
        )
    }

    override fun toDto(domain: AccountProfile): ProfileDto {
        return ProfileDto(
            id = domain.id,
            name = domain.name,
            color = domain.color,
            avatar = avatarMapper.toDto(domain.avatar),
        )
    }
}

class DefaultAvatarDataMapper : AvatarDataMapper {

    override fun toDomain(dto: AvatarDto): Avatar {
        return when (dto.avatarType) {
            AvatarTypeDto.MONOGRAM -> Avatar.Monogram(
                accountId = dto.accountId,
                value = dto.avatarMonogram ?: DEFAULT_MONOGRAM,
            )

            AvatarTypeDto.IMAGE -> {
                val uri = dto.avatarImageUri

                if (uri.isNullOrEmpty()) {
                    Avatar.Monogram(
                        accountId = dto.accountId,
                        value = DEFAULT_MONOGRAM,
                    )
                } else {
                    Avatar.Image(
                        accountId = dto.accountId,
                        uri = uri,
                    )
                }
            }

            AvatarTypeDto.ICON -> {
                val name = dto.avatarIconName

                if (name.isNullOrEmpty()) {
                    Avatar.Monogram(
                        accountId = dto.accountId,
                        value = DEFAULT_MONOGRAM,
                    )
                } else {
                    Avatar.Icon(
                        accountId = dto.accountId,
                        name = name,
                    )
                }
            }
        }
    }

    override fun toDto(domain: Avatar): AvatarDto {
        return AvatarDto(
            accountId = domain.accountId,
            avatarType = when (domain) {
                is Avatar.Monogram -> AvatarTypeDto.MONOGRAM
                is Avatar.Image -> AvatarTypeDto.IMAGE
                is Avatar.Icon -> AvatarTypeDto.ICON
            },
            avatarMonogram = if (domain is Avatar.Monogram) domain.value else null,
            avatarImageUri = if (domain is Avatar.Image) domain.uri else null,
            avatarIconName = if (domain is Avatar.Icon) domain.name else null,
        )
    }

    private companion object {
        const val DEFAULT_MONOGRAM = "XX"
    }
}
