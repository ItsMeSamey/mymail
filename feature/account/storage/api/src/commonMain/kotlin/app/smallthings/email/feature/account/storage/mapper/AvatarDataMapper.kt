package app.smallthings.email.feature.account.storage.mapper

import app.smallthings.email.core.architecture.data.DataMapper
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.storage.profile.AvatarDto

interface AvatarDataMapper : DataMapper<Avatar, AvatarDto>
