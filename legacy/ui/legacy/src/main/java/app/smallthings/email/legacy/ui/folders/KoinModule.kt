package app.smallthings.email.legacy.ui.folders

import app.smallthings.email.compat.legacy.ui.folder.FolderIconProvider
import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import org.koin.dsl.module

val foldersUiModule = module {
    factory { FolderNameFormatter(resources = get()) }
    factory { FolderIconProvider() }
}
