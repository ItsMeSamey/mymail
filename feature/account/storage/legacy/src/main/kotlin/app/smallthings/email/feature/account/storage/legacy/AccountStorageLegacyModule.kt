package app.smallthings.email.feature.account.storage.legacy

import app.smallthings.email.feature.account.storage.legacy.mapper.DefaultAccountProfileDataMapper
import app.smallthings.email.feature.account.storage.legacy.mapper.DefaultAvatarDataMapper
import app.smallthings.email.feature.account.storage.legacy.serializer.ServerSettingsDtoSerializer
import app.smallthings.email.feature.account.storage.mapper.AccountProfileDataMapper
import app.smallthings.email.feature.account.storage.mapper.AvatarDataMapper
import org.koin.dsl.module

val featureAccountStorageLegacyModule = module {
    factory<AvatarDataMapper> {
        DefaultAvatarDataMapper()
    }

    factory<AccountProfileDataMapper> {
        DefaultAccountProfileDataMapper(
            avatarMapper = get(),
        )
    }

    factory { ServerSettingsDtoSerializer() }

    factory<AvatarDtoStorageHandler> {
        LegacyAvatarDtoStorageHandler()
    }

    factory<ProfileDtoStorageHandler> {
        LegacyProfileDtoStorageHandler(
            avatarDtoStorageHandler = get(),
        )
    }

    single<AccountStorageHandler> {
        LegacyAccountStorageHandler(
            serverSettingsDtoSerializer = get(),
            profileDtoStorageHandler = get(),
            logger = get(),
        )
    }
}
