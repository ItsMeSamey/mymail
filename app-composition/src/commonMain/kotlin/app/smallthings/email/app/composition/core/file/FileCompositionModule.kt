package app.smallthings.email.app.composition.core.file

import app.smallthings.email.core.file.DefaultFileManager
import app.smallthings.email.core.file.FileManager
import org.koin.dsl.module

internal val fileCompositionModule = module {
    single<FileManager> {
        DefaultFileManager(
            fileSystem = get(),
        )
    }
}
