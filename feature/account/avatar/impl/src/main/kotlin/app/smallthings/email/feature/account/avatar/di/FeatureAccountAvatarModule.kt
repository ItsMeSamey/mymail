package app.smallthings.email.feature.account.avatar.di

import kotlin.time.ExperimentalTime
import app.smallthings.email.feature.account.avatar.AvatarImageRepository
import app.smallthings.email.feature.account.avatar.data.AvatarDataContract.DataSource
import app.smallthings.email.feature.account.avatar.data.DefaultAvatarImageRepository
import app.smallthings.email.feature.account.avatar.data.datasource.LocalAvatarImageDataSource
import org.koin.dsl.module

@OptIn(ExperimentalTime::class)
val featureAccountAvatarModule = module {
    single<DataSource.LocalAvatarImage> {
        LocalAvatarImageDataSource(
            fileManager = get(),
            directoryProvider = get(),
            mimeTypeResolver = get(),
            clock = get(), // fetch the app's global 'Clock'
        )
    }

    single<AvatarImageRepository> {
        DefaultAvatarImageRepository(
            localDataSource = get(),
        )
    }
}
