package app.smallthings.email.app.common.core.file

import com.eygraber.uri.toAndroidUri
import app.smallthings.email.core.file.AndroidDirectoryProvider
import app.smallthings.email.core.file.AndroidFileSystemManager
import app.smallthings.email.core.file.AndroidMimeTypeProvider
import app.smallthings.email.core.file.AndroidMimeTypeResolver
import app.smallthings.email.core.file.DirectoryProvider
import app.smallthings.email.core.file.FileSystemManager
import app.smallthings.email.core.file.MimeTypeResolver
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

internal val appCommonFileModule = module {
    single<FileSystemManager> {
        AndroidFileSystemManager(
            contentResolver = androidContext().contentResolver,
        )
    }

    single<DirectoryProvider> {
        AndroidDirectoryProvider(
            context = androidContext(),
        )
    }

    single<AndroidMimeTypeProvider> {
        val contentResolver = androidContext().contentResolver

        AndroidMimeTypeProvider { uri ->
            contentResolver.getType(uri.toAndroidUri())
        }
    }

    single<MimeTypeResolver> {
        AndroidMimeTypeResolver(
            mimeTypeProvider = get(),
        )
    }
}
