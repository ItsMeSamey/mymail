package app.smallthings.email.feature.account.storage.mapper

import app.smallthings.email.core.architecture.data.DataMapper
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.profile.AccountProfile
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto

interface AccountProfileDataMapper : DataMapper<AccountProfile, ProfileDto>

interface AvatarDataMapper : DataMapper<Avatar, AvatarDto>
